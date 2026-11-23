package solver.verified;

import java.io.BufferedReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * Focused checks for the 24-direction, 15-metre mast atlas. Independent main;
 * not wired into Maven's normal test phase. The final INFO is a boundary-model
 * sensitivity experiment, not a pass/fail assertion of physical accuracy.
 */
public final class MastChecks {
    private static final Path DEFAULT_DEM = Paths.get("data/uslon/verkhny_uslon_dem_129.csv");

    private MastChecks() {}

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        if (args.length > 1) throw new IllegalArgumentException("Expected optional path to the reference DEM CSV");
        Path demPath = args.length == 1 ? Paths.get(args[0]) : DEFAULT_DEM;
        cardinalUniformFlows();
        Terrain terrain = Terrain.load(demPath);
        realTerrainAlignment(terrain);
        fixedPlaneExport();
        boundarySensitivity(terrain);
        System.out.println("MAST CHECKS PASSED; boundary sensitivity above is INFO, not a physical-validation pass");
    }

    private static SimulationConfig atlasConfig() {
        SimulationConfig c = new SimulationConfig();
        c.nx = 48; c.ny = 48; c.nz = 72;
        c.zMin = 5; c.zMax = 725;
        c.sliceAgl = 15; c.mastHeight = 15;
        c.waterLevel = 45; c.waterMaskMaxTerrain = 45.5;
        c.exportVolume = false; c.renderResults = false;
        return c;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void close(double actual, double expected, double tolerance, String message) {
        require(Double.isFinite(actual) && Math.abs(actual - expected) <= tolerance,
                message + ": actual=" + actual + ", expected=" + expected);
    }

    private static void cardinalUniformFlows() {
        for (double angle : new double[]{0, 90, 180, 270}) {
            SimulationConfig c = atlasConfig();
            c.nx = 8; c.ny = 8; c.nz = 8;
            c.lengthX = 80; c.lengthY = 80; c.zMax = 85;
            c.windFromDegrees = angle; c.freeSlipBottom = true;
            c.pressureTolerance = 1e-10;
            MacSolver s = new MacSolver(c, Terrain.flat(-40, 40, -40, 40, -100));
            s.initialize();
            for (int step = 0; step < 10; step++) s.advance(Math.min(0.1, s.stableDt()));
            double maxError = 0;
            for (MacSolver.Face f : new MacSolver.Face[]{s.u, s.v, s.w}) {
                for (int id = 0; id < f.values.length; id++) {
                    double expected = f.type[id] == 0 ? 0 : f.component == 0 ? s.uIn : f.component == 1 ? s.vIn : 0;
                    maxError = Math.max(maxError, Math.abs(f.values[id] - expected));
                }
            }
            double[] d = s.diagnostics();
            require(maxError < 1e-11, "Cardinal uniform flow changed at " + angle);
            require(d[0] < 1e-12 && d[4] < 1e-12, "Cardinal mass balance failed at " + angle);
            System.out.printf(Locale.ROOT,
                    "PASS cardinal_uniform: from_deg=%.0f steps=10 max_error=%.12g div_rms=%.12g relative_flux=%.12g%n",
                    angle, maxError, d[0], d[4]);
        }
    }

    private static void realTerrainAlignment(Terrain terrain) {
        SimulationConfig c = atlasConfig();
        MacSolver s = new MacSolver(c, terrain);
        boolean[] mask = WindSimulation.mastWaterMask(s);
        int candidates = 0, selected = 0;
        double minGap = Double.POSITIVE_INFINITY, maxGap = 0;
        double mastZ = c.waterLevel + c.mastHeight;
        for (int j = 0; j < s.ny; j++) for (int i = 0; i < s.nx; i++) {
            int id = j * s.nx + i;
            double h = s.ground[id], aglZ = h + c.sliceAgl;
            int k = (int) Math.floor((aglZ - c.zMin) / s.dz - 0.5);
            require(s.isFluid(i, j, k) && s.isFluid(i, j, k + 1), "AGL bracket enters solid or leaves domain");
            minGap = Math.min(minGap, s.z(k) - h);
            maxGap = Math.max(maxGap, s.z(k) - h);
            if (h <= c.waterMaskMaxTerrain) candidates++;
            if (mask[id]) {
                selected++;
                int km = (int) Math.floor((mastZ - c.zMin) / s.dz - 0.5);
                require(s.isFluid(i, j, km) && s.isFluid(i, j, km + 1), "Fixed mast bracket enters solid or leaves domain");
                close(s.z(km), mastZ, 1e-12, "Mast is not aligned with the intended cell centre");
                int surfaceFace = (int) Math.round((c.waterLevel - c.zMin) / s.dz);
                close(c.zMin + surfaceFace * s.dz, c.waterLevel, 1e-12, "DEM water surface does not align with a MAC face");
                require(s.w.type[s.w.index(i, j, surfaceFace)] == 0, "Water surface is not impermeable");
                require(s.w.type[s.w.index(i, j, surfaceFace + 1)] == 1, "First face above water is not open fluid");
            }
        }
        require(minGap > 0, "AGL lower bracket is not above the terrain");
        require(selected > 0 && selected <= candidates, "Invalid largest-component water mask");
        System.out.printf(Locale.ROOT,
                "PASS real_dem_alignment: grid=48x48x72 agl_brackets=%d failures=0 lower_gap_min_m=%.12g lower_gap_max_m=%.12g threshold_cells=%d largest_component_cells=%d water_face_m=45 mast_z_m=60%n",
                s.nxy, minGap, maxGap, candidates, selected);
    }

    private static void fixedPlaneExport() throws Exception {
        Path scratch = Files.createTempDirectory("windmodel-mast-check-");
        try {
            // A slightly elevated plane distinguishes fixed z=60 from h+15=60.25.
            Path demPath = scratch.resolve("synthetic-plane.csv");
            String csv = "ix,iy,x_m,y_m,latitude,longitude,elevation_m\n"
                    + "0,0,-40,-40,-0.001,-0.001,45.25\n"
                    + "1,0,40,-40,-0.001,0.001,45.25\n"
                    + "0,1,-40,40,0.001,-0.001,45.25\n"
                    + "1,1,40,40,0.001,0.001,45.25\n";
            Files.write(demPath, csv.getBytes(StandardCharsets.UTF_8));
            SimulationConfig c = atlasConfig();
            c.nx = 8; c.ny = 8; c.lengthX = 80; c.lengthY = 80;
            c.terrainFile = demPath.toString();
            c.caseName = "synthetic-export-fixture";
            MacSolver s = new MacSolver(c, Terrain.load(demPath));
            // Deliberately prescribed linear fields test extraction, not a PDE solution.
            for (MacSolver.Face f : new MacSolver.Face[]{s.u, s.v, s.w}) {
                for (int k = 0; k < f.sz; k++) for (int j = 0; j < f.sy; j++) for (int i = 0; i < f.sx; i++) {
                    int id = f.index(i, j, k);
                    double z = c.zMin + (k + (f.component == 2 ? 0 : 0.5)) * s.dz;
                    if (f.type[id] != 0) f.values[id] = z * (f.component == 0 ? 0.1 : f.component == 1 ? 0.3 : 0.05);
                }
            }
            for (int id : s.active) s.pressure[id] = 0.5 * s.z(id / s.nxy);
            WindSimulation.writeOutputs(s, scratch, 0);
            require(!Files.exists(scratch.resolve("volume.vtk")), "export_volume=false was ignored");
            List<String> mastRows = Files.readAllLines(scratch.resolve("mast-water.csv"), StandardCharsets.UTF_8);
            require(mastRows.size() == s.nxy + 1, "Wrong mast CSV row count");
            for (int line = 1; line < mastRows.size(); line++) {
                String[] fields = mastRows.get(line).split(",");
                require(fields.length == 16 && fields[15].equals("1"), "Flat candidate-water plane was not fully exported");
                close(Double.parseDouble(fields[7]), 60, 1e-9, "Mast export used AGL instead of a fixed plane");
                close(Double.parseDouble(fields[8]), 14.75, 1e-9, "Mast CSV AGL did not reflect local DEM height");
                close(Double.parseDouble(fields[9]), 6, 1e-9, "Wrong interpolated east velocity");
                close(Double.parseDouble(fields[10]), 18, 1e-9, "Wrong interpolated north velocity");
                close(Double.parseDouble(fields[11]), 3, 1e-9, "Wrong interpolated vertical velocity");
                close(Double.parseDouble(fields[13]), 30, 1e-9, "Wrong interpolated pressure");
                close(Double.parseDouble(fields[14]), Math.hypot(6, 18), 1e-8, "Horizontal speed includes vertical velocity");
                close(Double.parseDouble(fields[12]), Math.sqrt(6 * 6 + 18 * 18 + 3 * 3), 1e-8, "Wrong total speed");
            }
            try (BufferedReader rows = Files.newBufferedReader(scratch.resolve("slice.csv"), StandardCharsets.UTF_8)) {
                rows.readLine();
                String[] fields = rows.readLine().split(",");
                close(Double.parseDouble(fields[7]), 60.25, 1e-9, "Original AGL slice changed into a fixed plane");
                close(Double.parseDouble(fields[9]), 6.025, 1e-9, "Original AGL interpolation is incorrect");
            }
            Properties metadata = new Properties();
            try (Reader reader = Files.newBufferedReader(scratch.resolve("metadata.properties"), StandardCharsets.UTF_8)) {
                metadata.load(reader);
            }
            close(Double.parseDouble(metadata.getProperty("mast_height_m")), 15, 1e-12, "Missing mast height metadata");
            close(Double.parseDouble(metadata.getProperty("mast_plane_z_m")), 60, 1e-12, "Missing fixed-plane metadata");
            require(metadata.getProperty("water_mask_method", "").contains("4-connected"), "Missing mask provenance");
            System.out.println("PASS fixed_plane_export: 64 points; z=60 distinct from AGL z=60.25; components, horizontal/3D speed, metadata and disabled volume checked");
        } finally {
            try (Stream<Path> paths = Files.walk(scratch)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.deleteIfExists(path);
            }
        }
    }

    private static void boundarySensitivity(Terrain terrain) {
        MacSolver[] s = new MacSolver[2];
        for (int a = 0; a < s.length; a++) {
            SimulationConfig c = atlasConfig();
            c.windFromDegrees = a == 0 ? 0 : 0.01;
            s[a] = new MacSolver(c, terrain);
            s[a].initialize();
        }
        boolean[] mask = WindSimulation.mastWaterMask(s[0]);
        int count = 0, interiorCount = 0;
        double sum2 = 0, max = 0, interior2 = 0;
        double[] speedSum = new double[2], speedMin = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY}, speedMax = new double[2];
        int k = (int) Math.round((60 - s[0].config.zMin) / s[0].dz - 0.5);
        for (int j = 0; j < s[0].ny; j++) for (int i = 0; i < s[0].nx; i++) {
            if (!mask[j * s[0].nx + i]) continue;
            count++;
            double du = s[0].centerU(i, j, k) - s[1].centerU(i, j, k);
            double dv = s[0].centerV(i, j, k) - s[1].centerV(i, j, k);
            double d2 = du * du + dv * dv;
            sum2 += d2; max = Math.max(max, Math.sqrt(d2));
            if (i >= 5 && i < s[0].nx - 5 && j >= 5 && j < s[0].ny - 5) { interiorCount++; interior2 += d2; }
            for (int a = 0; a < s.length; a++) {
                double speed = Math.hypot(s[a].centerU(i, j, k), s[a].centerV(i, j, k));
                speedSum[a] += speed; speedMin[a] = Math.min(speedMin[a], speed); speedMax[a] = Math.max(speedMax[a], speed);
            }
        }
        for (int a = 0; a < s.length; a++) System.out.printf(Locale.ROOT,
                "INFO cardinal_boundary_initial: from_deg=%.2f time_s=0 water_cells=%d horizontal_min_mps=%.12g horizontal_mean_mps=%.12g horizontal_max_mps=%.12g%n",
                s[a].config.windFromDegrees, count, speedMin[a], speedSum[a] / count, speedMax[a]);
        System.out.printf(Locale.ROOT,
                "INFO cardinal_boundary_sensitivity: initial_projection_only input_vector_delta_mps=%.12g water_vector_rms_delta_mps=%.12g max_delta_mps=%.12g interior_cells=%d interior_rms_delta_mps=%.12g; boundary condition changes at the exact cardinal angle, NOT a meteorological prediction%n",
                20 * Math.sin(Math.toRadians(0.01) / 2), Math.sqrt(sum2 / count), max,
                interiorCount, Math.sqrt(interior2 / interiorCount));
    }
}
