package solver.verified;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Compares two completed physical-time snapshots on different horizontal grids.
 * This is a two-grid sensitivity estimate, not a convergence certificate.
 * Usage: GridComparison fineDir coarseDir outDir
 */
public final class GridComparison {
    private static final String HEADER = "ix,iy,x_m,y_m,latitude,longitude,terrain_m,z_m,agl_m,u_mps,v_mps,w_mps,speed_mps,pressure_m2ps2";
    private static final double METRE_TOLERANCE = 1.0e-6;
    private static final double INNER_LIMIT_M = 4000.0;
    private static final double BOUNDARY_EXCLUSION_M = 1000.0;

    private GridComparison() { }

    public static void main(String[] args) throws IOException {
        if (args.length != 3) {
            throw new IllegalArgumentException("Usage: GridComparison <fineDir> <coarseDir> <outDir>");
        }
        Snapshot fine = Snapshot.load(Paths.get(args[0]));
        Snapshot coarse = Snapshot.load(Paths.get(args[1]));
        validateSameScenario(fine, coarse);
        if (!(fine.dx < coarse.dx) || !(fine.dy < coarse.dy)) {
            throw new IOException("The first snapshot must have finer spacing in both horizontal directions");
        }

        // Restrict to the common interpolation support and exclude the physical
        // boundary strip. For the centred 10 km case this is [-4000,4000]^2.
        double lowX = Math.max(-INNER_LIMIT_M, Math.max(fine.minX + BOUNDARY_EXCLUSION_M,
                Math.max(coarse.minX + BOUNDARY_EXCLUSION_M, coarse.firstX)));
        double highX = Math.min(INNER_LIMIT_M, Math.min(fine.maxX - BOUNDARY_EXCLUSION_M,
                Math.min(coarse.maxX - BOUNDARY_EXCLUSION_M, coarse.lastX)));
        double lowY = Math.max(-INNER_LIMIT_M, Math.max(fine.minY + BOUNDARY_EXCLUSION_M,
                Math.max(coarse.minY + BOUNDARY_EXCLUSION_M, coarse.firstY)));
        double highY = Math.min(INNER_LIMIT_M, Math.min(fine.maxY - BOUNDARY_EXCLUSION_M,
                Math.min(coarse.maxY - BOUNDARY_EXCLUSION_M, coarse.lastY)));
        if (!(highX > lowX) || !(highY > lowY)) {
            throw new IOException("No common interior remains after excluding the boundary strip");
        }

        List<ComparisonRow> rows = new ArrayList<>();
        Sum sumFine = new Sum(), sumCoarse = new Sum(), sumSquare = new Sum();
        Sum sumAbsolute = new Sum(), sumVectorSquare = new Sum(), sumWSquare = new Sum();
        for (Sample sample : fine.samples) {
            if (sample.x < lowX - METRE_TOLERANCE || sample.x > highX + METRE_TOLERANCE
                    || sample.y < lowY - METRE_TOLERANCE || sample.y > highY + METRE_TOLERANCE) {
                continue;
            }
            Interpolated c = coarse.interpolate(sample.x, sample.y);
            double difference = sample.speed - c.speed;
            double du = sample.u - c.u;
            double dv = sample.v - c.v;
            double dw = sample.w - c.w;
            sumFine.add(sample.speed);
            sumCoarse.add(c.speed);
            sumSquare.add(difference * difference);
            sumAbsolute.add(Math.abs(difference));
            sumVectorSquare.add(du * du + dv * dv + dw * dw);
            sumWSquare.add(dw * dw);
            rows.add(new ComparisonRow(sample, c, difference));
        }
        int count = rows.size();
        if (count == 0) {
            throw new IOException("No fine-grid centres lie in the common interior");
        }
        double meanFine = sumFine.value / count;
        double meanCoarse = sumCoarse.value / count;
        double rmsSpeed = Math.sqrt(sumSquare.value / count);
        double meanAbsolute = sumAbsolute.value / count;
        double rmsVector = Math.sqrt(sumVectorSquare.value / count);
        double rmsW = Math.sqrt(sumWSquare.value / count);
        double relativeRms = rmsSpeed / fine.windSpeed;
        requireFinite("comparison metrics", meanFine, meanCoarse, rmsSpeed, meanAbsolute, rmsVector, rmsW, relativeRms);

        Path out = Paths.get(args[2]);
        Files.createDirectories(out);
        try (BufferedWriter csv = Files.newBufferedWriter(out.resolve("comparison.csv"), StandardCharsets.UTF_8)) {
            csv.write("x_m,y_m,fine_speed_mps,coarse_interpolated_speed_mps,speed_difference_mps,fine_w_mps,coarse_interpolated_w_mps\n");
            for (ComparisonRow row : rows) {
                csv.write(String.format(Locale.ROOT, "%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f%n",
                        row.sample.x, row.sample.y, row.sample.speed, row.coarse.speed,
                        row.difference, row.sample.w, row.coarse.w));
            }
        }
        String note = "Two-grid sensitivity estimate, NOT convergence certification. "
                + "Equal physical time, inlet, AGL, terrain source, viscosity and domain were checked. "
                + "Coarse scalar speed and each velocity component are interpolated separately with bilinear interpolation "
                + "to fine-grid centres on the sampled AGL surface. RMS values are equally weighted over those centres. "
                + "The boundary strip is excluded. A two-grid comparison does not establish asymptotic order, "
                + "grid independence, stationarity, turbulence-model accuracy or agreement with observed weather.";
        String json = String.format(Locale.ROOT,
                "{\n  \"count\": %d,\n  \"fine_case\": %s,\n  \"coarse_case\": %s,\n"
                + "  \"time_s\": %.12g,\n  \"wind_speed_mps\": %.12g,\n  \"wind_from_deg\": %.12g,\n"
                + "  \"slice_agl_m\": %.12g,\n  \"nu_m2ps\": %.12g,\n  \"terrain_sha256\": %s,\n"
                + "  \"grids\": {\n    \"fine\": %s,\n    \"coarse\": %s\n  },\n"
                + "  \"domain\": {\n    \"x_min_m\": %.12g, \"x_max_m\": %.12g,\n"
                + "    \"y_min_m\": %.12g, \"y_max_m\": %.12g,\n"
                + "    \"z_min_m\": %.12g, \"z_max_m\": %.12g,\n"
                + "    \"comparison_x_min_m\": %.12g, \"comparison_x_max_m\": %.12g,\n"
                + "    \"comparison_y_min_m\": %.12g, \"comparison_y_max_m\": %.12g,\n"
                + "    \"boundary_exclusion_m\": %.12g\n  },\n"
                + "  \"meanSpeedFine\": %.12g,\n  \"meanSpeedCoarseInterpolated\": %.12g,\n"
                + "  \"speedRmsDifference_mps\": %.12g,\n  \"speedMeanAbsDifference_mps\": %.12g,\n"
                + "  \"vectorRmsDifference_mps\": %.12g,\n  \"wRmsDifference_mps\": %.12g,\n"
                + "  \"speedRmsRelativeToInlet\": %.12g,\n  \"meanSpeedUnit\": \"m/s\",\n"
                + "  \"convergence_certified\": false,\n  \"note\": %s\n}\n",
                count, quote(fine.caseName), quote(coarse.caseName), fine.time, fine.windSpeed,
                normalizeDegrees(fine.windFrom), fine.sliceAgl, fine.viscosity, quote(fine.terrainHash),
                fine.gridJson(), coarse.gridJson(), fine.minX, fine.maxX, fine.minY, fine.maxY,
                fine.zMin, fine.zMax, lowX, highX, lowY, highY, BOUNDARY_EXCLUSION_M,
                meanFine, meanCoarse, rmsSpeed, meanAbsolute, rmsVector, rmsW, relativeRms, quote(note));
        Files.write(out.resolve("comparison.json"), json.getBytes(StandardCharsets.UTF_8));
        System.out.printf(Locale.ROOT, "Compared %d centres: speed RMS %.6f m/s, vector RMS %.6f m/s, speed RMS / inlet %.6f%n",
                count, rmsSpeed, rmsVector, relativeRms);
    }

    private static void validateSameScenario(Snapshot a, Snapshot b) throws IOException {
        same("time_s", a.time, b.time, 1.0e-6);
        same("wind_speed_mps", a.windSpeed, b.windSpeed, 1.0e-9);
        double angularDifference = Math.abs(normalizeDegrees(a.windFrom) - normalizeDegrees(b.windFrom));
        if (Math.min(angularDifference, 360.0 - angularDifference) > 1.0e-9) {
            throw new IOException("Cannot compare different wind_from_deg values");
        }
        same("slice_agl_m", a.sliceAgl, b.sliceAgl, METRE_TOLERANCE);
        same("nu_m2ps", a.viscosity, b.viscosity, 1.0e-12);
        same("domain x_min", a.minX, b.minX, METRE_TOLERANCE);
        same("domain x_max", a.maxX, b.maxX, METRE_TOLERANCE);
        same("domain y_min", a.minY, b.minY, METRE_TOLERANCE);
        same("domain y_max", a.maxY, b.maxY, METRE_TOLERANCE);
        same("z_min_m", a.zMin, b.zMin, METRE_TOLERANCE);
        same("z_max_m", a.zMax, b.zMax, METRE_TOLERANCE);
        same("center_lat", a.centerLat, b.centerLat, 2.0e-9);
        same("center_lon", a.centerLon, b.centerLon, 2.0e-9);
        same("latitude scale", a.latitudeSlope, b.latitudeSlope, 1.0e-12);
        same("longitude scale", a.longitudeSlope, b.longitudeSlope, 1.0e-12);
        for (String key : new String[] {"terrain_sha256", "solver", "boundary_conditions", "initial_condition"}) {
            String av = required(a.metadata, key, a.directory);
            String bv = required(b.metadata, key, b.directory);
            if (!av.equals(bv)) {
                throw new IOException("Cannot compare snapshots with different " + key);
            }
        }
    }

    private static final class Snapshot {
        Path directory;
        final Properties metadata = new Properties();
        int nx, ny, nz;
        double dx, dy, dz, firstX, lastX, firstY, lastY, minX, maxX, minY, maxY;
        double time, windSpeed, windFrom, sliceAgl, viscosity, zMin, zMax, centerLat, centerLon;
        double latitudeSlope, longitudeSlope;
        String caseName, terrainHash;
        Sample[] samples;

        static Snapshot load(Path directory) throws IOException {
            Snapshot s = new Snapshot();
            s.directory = directory;
            try (Reader reader = Files.newBufferedReader(directory.resolve("metadata.properties"), StandardCharsets.UTF_8)) {
                s.metadata.load(reader);
            }
            s.nx = integer(s.metadata, "nx", directory);
            s.ny = integer(s.metadata, "ny", directory);
            s.nz = integer(s.metadata, "nz", directory);
            if (s.nx < 2 || s.ny < 2 || s.nz < 2 || (long) s.nx * s.ny > 10000000L) {
                throw new IOException(directory + ": unsupported or invalid grid dimensions");
            }
            s.dx = s.number("dx_m"); s.dy = s.number("dy_m"); s.dz = s.number("dz_m");
            s.time = s.number("time_s"); s.windSpeed = s.number("wind_speed_mps");
            s.windFrom = s.number("wind_from_deg"); s.sliceAgl = s.number("slice_agl_m");
            s.viscosity = s.number("nu_m2ps"); s.zMin = s.number("z_min_m"); s.zMax = s.number("z_max_m");
            s.centerLat = s.number("center_lat"); s.centerLon = s.number("center_lon");
            s.caseName = required(s.metadata, "case_name", directory);
            s.terrainHash = required(s.metadata, "terrain_sha256", directory);
            if (!(s.dx > 0) || !(s.dy > 0) || !(s.dz > 0) || !(s.windSpeed > 0)
                    || !(s.sliceAgl > 0) || s.time < 0 || s.viscosity < 0 || !(s.zMax > s.zMin)) {
                throw new IOException(directory + ": invalid physical metadata");
            }
            same("vertical domain versus nz * dz", s.zMax - s.zMin, s.nz * s.dz, METRE_TOLERANCE);
            s.samples = new Sample[s.nx * s.ny];
            int count = 0;
            try (BufferedReader reader = Files.newBufferedReader(directory.resolve("slice.csv"), StandardCharsets.UTF_8)) {
                String line = reader.readLine();
                if (line != null && line.startsWith("\uFEFF")) line = line.substring(1);
                if (line == null || !HEADER.equals(line.trim())) {
                    throw new IOException(directory + ": unexpected slice.csv header");
                }
                int lineNumber = 1;
                while ((line = reader.readLine()) != null) {
                    lineNumber++;
                    if (line.trim().isEmpty()) continue;
                    String[] fields = line.split(",", -1);
                    if (fields.length != 14) throw new IOException(directory + ": slice.csv:" + lineNumber + ": expected 14 fields");
                    int ix, iy;
                    double[] values = new double[12];
                    try {
                        ix = Integer.parseInt(fields[0].trim());
                        iy = Integer.parseInt(fields[1].trim());
                        for (int k = 0; k < values.length; k++) values[k] = Double.parseDouble(fields[k + 2].trim());
                    } catch (NumberFormatException ex) {
                        throw new IOException(directory + ": slice.csv:" + lineNumber + ": invalid number", ex);
                    }
                    requireFinite(directory + ": slice.csv:" + lineNumber, values);
                    if (ix < 0 || ix >= s.nx || iy < 0 || iy >= s.ny) {
                        throw new IOException(directory + ": slice.csv:" + lineNumber + ": index outside metadata dimensions");
                    }
                    int index = iy * s.nx + ix;
                    if (s.samples[index] != null) throw new IOException(directory + ": duplicate slice node (" + ix + "," + iy + ")");
                    Sample sample = new Sample(values);
                    if (sample.speed < 0 || Math.abs(sample.lat) > 90 || Math.abs(sample.lon) > 180) {
                        throw new IOException(directory + ": invalid speed or geographic coordinate at node " + index);
                    }
                    same("slice agl_m versus metadata at node " + index, sample.agl, s.sliceAgl, METRE_TOLERANCE);
                    same("z_m - terrain_m versus agl_m at node " + index, sample.z - sample.terrain, sample.agl, METRE_TOLERANCE);
                    double norm = Math.hypot(Math.hypot(sample.u, sample.v), sample.w);
                    same("speed_mps versus vector norm at node " + index, norm, sample.speed,
                            2.0e-8 * Math.max(1.0, sample.speed));
                    s.samples[index] = sample;
                    count++;
                }
            }
            if (count != s.samples.length) throw new IOException(directory + ": incomplete rectangular slice grid");
            s.validateGeometry();
            return s;
        }

        private void validateGeometry() throws IOException {
            Sample origin = samples[0];
            firstX = origin.x; lastX = samples[nx - 1].x;
            firstY = origin.y; lastY = samples[(ny - 1) * nx].y;
            minX = firstX - 0.5 * dx; maxX = lastX + 0.5 * dx;
            minY = firstY - 0.5 * dy; maxY = lastY + 0.5 * dy;
            requireFinite(directory + ": domain bounds", minX, maxX, minY, maxY);
            if (!(lastX > firstX) || !(lastY > firstY)) throw new IOException(directory + ": axes must increase east and north");
            same("horizontal x domain", maxX - minX, nx * dx, METRE_TOLERANCE);
            same("horizontal y domain", maxY - minY, ny * dy, METRE_TOLERANCE);
            latitudeSlope = (samples[(ny - 1) * nx].lat - origin.lat) / (lastY - firstY);
            longitudeSlope = (samples[nx - 1].lon - origin.lon) / (lastX - firstX);
            requireFinite(directory + ": geographic scales", latitudeSlope, longitudeSlope);
            if (!(latitudeSlope > 0) || !(longitudeSlope > 0)) throw new IOException(directory + ": invalid north/east georeferencing");
            for (int iy = 0; iy < ny; iy++) {
                for (int ix = 0; ix < nx; ix++) {
                    Sample p = samples[iy * nx + ix];
                    same(directory + ": x at node " + ix + "," + iy, p.x, firstX + ix * dx, METRE_TOLERANCE);
                    same(directory + ": y at node " + ix + "," + iy, p.y, firstY + iy * dy, METRE_TOLERANCE);
                    same(directory + ": latitude at node " + ix + "," + iy, p.lat,
                            origin.lat + (p.y - firstY) * latitudeSlope, 2.0e-9);
                    same(directory + ": longitude at node " + ix + "," + iy, p.lon,
                            origin.lon + (p.x - firstX) * longitudeSlope, 2.0e-9);
                }
            }
            same(directory + ": geographic centre latitude", centerLat,
                    origin.lat + (0.5 * (minY + maxY) - firstY) * latitudeSlope, 2.0e-9);
            same(directory + ": geographic centre longitude", centerLon,
                    origin.lon + (0.5 * (minX + maxX) - firstX) * longitudeSlope, 2.0e-9);
        }

        Interpolated interpolate(double x, double y) throws IOException {
            if (!Double.isFinite(x) || !Double.isFinite(y)
                    || x < firstX - METRE_TOLERANCE || x > lastX + METRE_TOLERANCE
                    || y < firstY - METRE_TOLERANCE || y > lastY + METRE_TOLERANCE) {
                throw new IOException("Requested point outside coarse interpolation support: " + x + "," + y);
            }
            double gx = (Math.max(firstX, Math.min(lastX, x)) - firstX) / dx;
            double gy = (Math.max(firstY, Math.min(lastY, y)) - firstY) / dy;
            int ix = Math.min(nx - 2, (int) Math.floor(gx));
            int iy = Math.min(ny - 2, (int) Math.floor(gy));
            double tx = Math.max(0, Math.min(1, gx - ix));
            double ty = Math.max(0, Math.min(1, gy - iy));
            Sample a = samples[iy * nx + ix], b = samples[iy * nx + ix + 1];
            Sample c = samples[(iy + 1) * nx + ix], d = samples[(iy + 1) * nx + ix + 1];
            Interpolated result = new Interpolated();
            result.speed = bilinear(a.speed, b.speed, c.speed, d.speed, tx, ty);
            result.u = bilinear(a.u, b.u, c.u, d.u, tx, ty);
            result.v = bilinear(a.v, b.v, c.v, d.v, tx, ty);
            result.w = bilinear(a.w, b.w, c.w, d.w, tx, ty);
            requireFinite("coarse interpolation", result.speed, result.u, result.v, result.w);
            return result;
        }

        double number(String key) throws IOException {
            String value = required(metadata, key, directory);
            try {
                double result = Double.parseDouble(value);
                requireFinite(directory + ": metadata " + key, result);
                return result;
            } catch (NumberFormatException ex) {
                throw new IOException(directory + ": invalid metadata " + key, ex);
            }
        }

        String gridJson() {
            return String.format(Locale.ROOT, "{\"nx\": %d, \"ny\": %d, \"nz\": %d, \"dx_m\": %.12g, \"dy_m\": %.12g, \"dz_m\": %.12g}",
                    nx, ny, nz, dx, dy, dz);
        }
    }

    private static final class Sample {
        final double x, y, lat, lon, terrain, z, agl, u, v, w, speed;
        Sample(double[] a) {
            x = a[0]; y = a[1]; lat = a[2]; lon = a[3]; terrain = a[4]; z = a[5];
            agl = a[6]; u = a[7]; v = a[8]; w = a[9]; speed = a[10];
        }
    }

    private static final class Interpolated {
        double speed, u, v, w;
    }

    private static final class ComparisonRow {
        final Sample sample;
        final Interpolated coarse;
        final double difference;
        ComparisonRow(Sample sample, Interpolated coarse, double difference) {
            this.sample = sample; this.coarse = coarse; this.difference = difference;
        }
    }

    /** Compensated addition, rejecting overflow instead of writing NaN/Infinity JSON. */
    private static final class Sum {
        double value, correction;
        void add(double addend) throws IOException {
            requireFinite("metric contribution", addend);
            double adjusted = addend - correction;
            double next = value + adjusted;
            correction = (next - value) - adjusted;
            value = next;
            requireFinite("metric sum", value, correction);
        }
    }

    private static double bilinear(double a, double b, double c, double d, double tx, double ty) {
        return ((1 - tx) * a + tx * b) * (1 - ty) + ((1 - tx) * c + tx * d) * ty;
    }

    private static void same(String label, double a, double b, double tolerance) throws IOException {
        requireFinite(label, a, b);
        if (Math.abs(a - b) > tolerance) throw new IOException("Mismatch in " + label + ": " + a + " versus " + b);
    }

    private static void requireFinite(String label, double... values) throws IOException {
        for (double value : values) if (!Double.isFinite(value)) throw new IOException("Non-finite value in " + label);
    }

    private static String required(Properties metadata, String key, Path path) throws IOException {
        String value = metadata.getProperty(key);
        if (value == null || value.trim().isEmpty()) throw new IOException(path + ": missing metadata key " + key);
        return value.trim();
    }

    private static int integer(Properties metadata, String key, Path path) throws IOException {
        try {
            return Integer.parseInt(required(metadata, key, path));
        } catch (NumberFormatException ex) {
            throw new IOException(path + ": invalid integer metadata " + key, ex);
        }
    }

    private static double normalizeDegrees(double value) { return (value % 360 + 360) % 360; }

    private static String quote(String value) {
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"': result.append("\\\""); break;
                case '\\': result.append("\\\\"); break;
                case '\n': result.append("\\n"); break;
                case '\r': result.append("\\r"); break;
                case '\t': result.append("\\t"); break;
                default:
                    if (ch < 0x20) result.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                    else result.append(ch);
            }
        }
        return result.append('"').toString();
    }
}
