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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/** One-direction vertical-resolution sensitivity, using observed fixed-height water fields. */
public final class MastRefinement {
    private static final String HEADER = "ix,iy,x_m,y_m,latitude,longitude,terrain_m,z_m,agl_m,u_mps,v_mps,w_mps,speed_mps,pressure_m2ps2,horizontal_speed_mps,water_mask";
    private MastRefinement() { }

    /** Arguments: fineDir coarseDir outDir. Requires the same horizontal nodes and water mask. */
    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("Usage: MastRefinement <fineDir> <coarseDir> <outDir>");
        Snapshot fine = Snapshot.load(Paths.get(args[0]));
        Snapshot coarse = Snapshot.load(Paths.get(args[1]));
        validateMatchingCases(fine, coarse);
        Metrics all = new Metrics(), interior = new Metrics();
        List<String> csv = new ArrayList<>();
        csv.add("ix,iy,x_m,y_m,interior_1km,fine_horizontal_speed_mps,coarse_horizontal_speed_mps,horizontal_speed_difference_mps,fine_total_speed_mps,coarse_total_speed_mps,fine_w_mps,coarse_w_mps,direction_eligible,direction_difference_deg,direction_weight_mps");
        for (int i = 0; i < fine.samples.length; i++) {
            Sample f = fine.samples[i], c = coarse.samples[i];
            for (int k = 0; k <= 6; k++) same("shared geometry, cell " + i + " field " + k, f.values[k], c.values[k], k == 2 || k == 3 ? 2e-9 : 1e-6);
            if (f.water != c.water) throw new IOException("Water masks differ at cell " + i);
            if (!f.water) continue;
            boolean inner = Math.abs(f.x()) <= 4000 + 1e-6 && Math.abs(f.y()) <= 4000 + 1e-6;
            boolean eligible = f.horizontal() >= 1 && c.horizontal() >= 1;
            double angle = eligible ? Math.toDegrees(Math.atan2(c.u() * f.v() - c.v() * f.u(), c.u() * f.u() + c.v() * f.v())) : Double.NaN;
            double weight = eligible ? .5 * (f.horizontal() + c.horizontal()) : 0;
            all.add(f, c, eligible, angle, weight);
            if (inner) interior.add(f, c, eligible, angle, weight);
            csv.add(String.format(Locale.ROOT, "%d,%d,%.9f,%.9f,%d,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%d,%s,%s",
                    i % fine.nx, i / fine.nx, f.x(), f.y(), inner ? 1 : 0, f.horizontal(), c.horizontal(),
                    f.horizontal() - c.horizontal(), f.speed(), c.speed(), f.w(), c.w(), eligible ? 1 : 0,
                    eligible ? String.format(Locale.ROOT, "%.9f", angle) : "NaN",
                    eligible ? String.format(Locale.ROOT, "%.9f", weight) : "NaN"));
        }
        if (all.count == 0 || interior.count == 0) throw new IOException("Empty common water region");
        Path out = Paths.get(args[2]); Files.createDirectories(out);
        Files.write(out.resolve("mast-refinement.csv"), csv, StandardCharsets.UTF_8);
        String note = "Only one wind direction is tested. The horizontal grid and physical time are identical, "
                + "while vertical cell size changes. This is a vertical-resolution sensitivity estimate, not "
                + "convergence certification for this direction or the 24-direction atlas. Water fields are sampled "
                + "at the same fixed physical height. Direction statistics require horizontal speed >= 1 m/s in both "
                + "runs, use the wrapped angle fine-minus-coarse, and are weighted by the arithmetic mean of the two "
                + "horizontal speeds. Interior statistics exclude a 1 km boundary strip. NaN direction entries in CSV "
                + "mean the speed criterion was not satisfied; they are excluded from angle statistics.";
        String json = String.format(Locale.ROOT,
                "{\n  \"wind_from_deg\": %.12g,\n  \"wind_speed_mps\": %.12g,\n  \"time_s\": %.12g,\n"
                + "  \"mast_height_m\": %.12g,\n  \"plane_z_m\": %.12g,\n"
                + "  \"fine_grid\": [%d,%d,%d],\n  \"coarse_grid\": [%d,%d,%d],\n"
                + "  \"fine_dz_m\": %.12g,\n  \"coarse_dz_m\": %.12g,\n"
                + "  \"all_water\": %s,\n  \"interior_water\": %s,\n"
                + "  \"convergence_certified\": false,\n  \"note\": \"%s\"\n}\n",
                fine.number("wind_from_deg"), fine.number("wind_speed_mps"), fine.number("time_s"),
                fine.number("mast_height_m"), fine.number("mast_plane_z_m"), fine.nx, fine.ny, fine.nz,
                coarse.nx, coarse.ny, coarse.nz, fine.number("dz_m"), coarse.number("dz_m"),
                all.json(fine.number("wind_speed_mps")), interior.json(fine.number("wind_speed_mps")), note);
        Files.write(out.resolve("mast-refinement.json"), json.getBytes(StandardCharsets.UTF_8));
        String readme = String.format(Locale.ROOT,
                "# Проверка вертикального разрешения: ветер от %.0f°\n\n"
                + "Сравнены реально завершённые расчёты в одинаковый момент **%.0f с** при одинаковом входном ветре **%.1f м/с**, "
                + "на одной горизонтальной сетке **%d×%d**, при общей плоскости **z = %.1f м** (15 м над условным уровнем воды DEM 45 м). "
                + "Вертикальные шаги: **%.1f м** и **%.1f м**. Использованы совпадающие узлы и маска акватории; пространственной интерполяции между горизонтальными сетками нет.\n\n"
                + "| Область | Узлов | RMS горизонтальной скорости, м/с | RMS вектора, м/с | Взвешенное среднее абсолютное расхождение направления, ° |\n"
                + "|---|---:|---:|---:|---:|\n"
                + "| Вся общая вода | %d | %.6f | %.6f | %s |\n"
                + "| Вода с отступом 1 км от границ | %d | %.6f | %.6f | %s |\n\n"
                + "Статистика угла учитывает только узлы с горизонтальной скоростью ≥1 м/с в обоих расчётах. Вес — среднее двух горизонтальных скоростей. "
                + "Полные метрики, включая RMS угла и вертикальной скорости, находятся в `mast-refinement.json`; значения по узлам — в `mast-refinement.csv`.\n\n"
                + "**Это проверка чувствительности к вертикальному шагу для одного направления, а не подтверждение сеточной сходимости всех 24 направлений.** "
                + "Горизонтальная сетка здесь не уточнялась. Маска воды получена из исторической DEM; это не обследованная береговая линия и не текущий уровень водохранилища.\n",
                fine.number("wind_from_deg"), fine.number("time_s"), fine.number("wind_speed_mps"), fine.nx, fine.ny,
                fine.number("mast_plane_z_m"), coarse.number("dz_m"), fine.number("dz_m"),
                all.count, all.horizontalRms(), all.vectorRms(), all.directionMeanText(),
                interior.count, interior.horizontalRms(), interior.vectorRms(), interior.directionMeanText());
        Files.write(out.resolve("README.md"), readme.getBytes(StandardCharsets.UTF_8));
        System.out.println(json);
    }

    private static void validateMatchingCases(Snapshot a, Snapshot b) throws IOException {
        if (a.nx != b.nx || a.ny != b.ny || !(a.number("dz_m") < b.number("dz_m"))) throw new IOException("Need identical horizontal grids and a strictly finer vertical grid first");
        Properties ac = a.config, bc = b.config;
        for (String key : Arrays.asList("case_name", "output", "nz")) { ac.remove(key); bc.remove(key); }
        if (!ac.equals(bc)) throw new IOException("Configurations differ in more than case/output/vertical cell count");
        for (String key : Arrays.asList("time_s", "wind_from_deg", "wind_speed_mps", "slice_agl_m", "mast_height_m",
                "water_level_m", "water_mask_max_terrain_m", "mast_plane_z_m", "z_min_m", "z_max_m", "nu_m2ps", "dx_m", "dy_m", "center_lat", "center_lon")) {
            same(key, a.number(key), b.number(key), key.equals("time_s") ? 1e-6 : 1e-9);
        }
        for (String key : Arrays.asList("terrain_sha256", "water_mask_method", "boundary_conditions", "initial_condition", "solver")) {
            if (a.meta.getProperty(key) == null || !a.meta.getProperty(key).equals(b.meta.getProperty(key))) throw new IOException("Mismatched " + key);
        }
    }

    private static final class Snapshot {
        Properties meta, config; int nx, ny, nz; Sample[] samples;
        static Snapshot load(Path directory) throws IOException {
            if (!Files.isRegularFile(directory.resolve("COMPLETED"))) throw new IOException("Snapshot is not marked complete: " + directory);
            Snapshot s = new Snapshot(); s.meta = properties(directory.resolve("metadata.properties")); s.config = properties(directory.resolve("case.properties"));
            Properties complete = properties(directory.resolve("COMPLETED"));
            if (!s.meta.getProperty("case_name", "").equals(complete.getProperty("case"))) throw new IOException("Completion marker has wrong case");
            same("completed time", s.number("time_s"), parse(complete.getProperty("time_s")), 1e-6);
            same("requested final time", s.number("time_s"), parse(s.config.getProperty("end_time_s")), 1e-6);
            s.nx = intValue(s.number("nx")); s.ny = intValue(s.number("ny")); s.nz = intValue(s.number("nz"));
            if (s.nx < 2 || s.ny < 2 || s.nz < 2 || (long) s.nx * s.ny > 10000000) throw new IOException("Invalid grid dimensions");
            s.samples = new Sample[s.nx * s.ny]; int count = 0;
            double dx = s.number("dx_m"), dy = s.number("dy_m"), lengthX = parse(s.config.getProperty("length_x_m")), lengthY = parse(s.config.getProperty("length_y_m"));
            same("horizontal length X", lengthX, s.nx * dx, 1e-6); same("horizontal length Y", lengthY, s.ny * dy, 1e-6);
            same("vertical length", s.number("z_max_m") - s.number("z_min_m"), s.nz * s.number("dz_m"), 1e-6);
            try (BufferedReader reader = Files.newBufferedReader(directory.resolve("mast-water.csv"), StandardCharsets.UTF_8)) {
                if (!HEADER.equals(reader.readLine())) throw new IOException("Unexpected mast field header");
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.trim().isEmpty()) continue;
                    String[] fields = line.split(",", -1); if (fields.length != 16) throw new IOException("Malformed mast field row");
                    int ix, iy, mask; double[] values = new double[13];
                    try {
                        ix = Integer.parseInt(fields[0]); iy = Integer.parseInt(fields[1]); mask = Integer.parseInt(fields[15]);
                        for (int k = 0; k < 13; k++) values[k] = Double.parseDouble(fields[k + 2]);
                    } catch (NumberFormatException ex) { throw new IOException("Invalid mast field number", ex); }
                    if (ix < 0 || ix >= s.nx || iy < 0 || iy >= s.ny || (mask != 0 && mask != 1)) throw new IOException("Invalid mast index/mask");
                    int id = iy * s.nx + ix; if (s.samples[id] != null) throw new IOException("Duplicate mast node");
                    Sample p = new Sample(values, mask == 1);
                    for (int k = 0; k <= 6; k++) finite(values[k]);
                    same("x geometry", p.x(), (ix + .5) * dx - lengthX / 2, 1e-6);
                    same("y geometry", p.y(), (iy + .5) * dy - lengthY / 2, 1e-6);
                    same("z geometry", values[5], s.number("mast_plane_z_m"), 1e-6);
                    same("AGL geometry", values[6], values[5] - values[4], 1e-6);
                    if (p.water) {
                        for (double value : values) finite(value);
                        same("horizontal norm", p.horizontal(), Math.hypot(p.u(), p.v()), 1e-7);
                        same("total norm", p.speed(), Math.hypot(Math.hypot(p.u(), p.v()), p.w()), 1e-7);
                        if (values[4] > s.number("water_mask_max_terrain_m") + 1e-8) throw new IOException("Water point exceeds terrain threshold");
                    }
                    s.samples[id] = p; count++;
                }
            }
            if (count != s.samples.length) throw new IOException("Incomplete mast field grid");
            return s;
        }
        double number(String key) throws IOException { return parse(meta.getProperty(key)); }
    }

    private static final class Sample {
        final double[] values; final boolean water;
        Sample(double[] values, boolean water) { this.values = values; this.water = water; }
        double x() { return values[0]; } double y() { return values[1]; }
        double u() { return values[7]; } double v() { return values[8]; } double w() { return values[9]; }
        double speed() { return values[10]; } double horizontal() { return values[12]; }
    }

    private static final class Metrics {
        int count, angleCount; double sumFine, sumCoarse, horizontalSquare, horizontalAbs, totalSquare, vectorSquare, wSquare;
        double angleWeight, angleWeightedAbs, angleWeightedSquare, angleAbs, angleSquare, maxAngle, sinWeighted, cosWeighted;
        void add(Sample f, Sample c, boolean eligible, double angle, double weight) throws IOException {
            count++; sumFine += f.horizontal(); sumCoarse += c.horizontal();
            double dh = f.horizontal() - c.horizontal(), ds = f.speed() - c.speed();
            double du = f.u() - c.u(), dv = f.v() - c.v(), dw = f.w() - c.w();
            horizontalSquare += dh * dh; horizontalAbs += Math.abs(dh); totalSquare += ds * ds;
            vectorSquare += du * du + dv * dv + dw * dw; wSquare += dw * dw;
            if (eligible) {
                angleCount++; angleWeight += weight; angleWeightedAbs += weight * Math.abs(angle);
                angleWeightedSquare += weight * angle * angle; angleAbs += Math.abs(angle); angleSquare += angle * angle;
                maxAngle = Math.max(maxAngle, Math.abs(angle));
                sinWeighted += weight * Math.sin(Math.toRadians(angle)); cosWeighted += weight * Math.cos(Math.toRadians(angle));
            }
            for (double value : new double[] {sumFine, sumCoarse, horizontalSquare, horizontalAbs, totalSquare, vectorSquare, wSquare,
                    angleWeight, angleWeightedAbs, angleWeightedSquare, angleAbs, angleSquare, maxAngle, sinWeighted, cosWeighted}) finite(value);
        }
        double horizontalRms() { return Math.sqrt(horizontalSquare / count); }
        double vectorRms() { return Math.sqrt(vectorSquare / count); }
        String directionMeanText() { return angleCount == 0 ? "—" : String.format(Locale.ROOT, "%.6f", angleWeightedAbs / angleWeight); }
        String json(double inlet) {
            String angle = angleCount == 0
                    ? "\"directionWeightedMeanAbs_deg\": null, \"directionWeightedRms_deg\": null, \"directionMeanAbs_deg\": null, \"directionRms_deg\": null, \"directionMaxAbs_deg\": null, \"directionWeightedSignedCircularMean_deg\": null"
                    : String.format(Locale.ROOT, "\"directionWeightedMeanAbs_deg\": %.12g, \"directionWeightedRms_deg\": %.12g, \"directionMeanAbs_deg\": %.12g, \"directionRms_deg\": %.12g, \"directionMaxAbs_deg\": %.12g, \"directionWeightedSignedCircularMean_deg\": %.12g",
                            angleWeightedAbs / angleWeight, Math.sqrt(angleWeightedSquare / angleWeight), angleAbs / angleCount,
                            Math.sqrt(angleSquare / angleCount), maxAngle, Math.toDegrees(Math.atan2(sinWeighted, cosWeighted)));
            return String.format(Locale.ROOT,
                    "{\n    \"count\": %d,\n    \"fineMeanHorizontalSpeed_mps\": %.12g,\n    \"coarseMeanHorizontalSpeed_mps\": %.12g,\n"
                    + "    \"horizontalSpeedRmsDifference_mps\": %.12g,\n    \"horizontalSpeedMeanAbsDifference_mps\": %.12g,\n"
                    + "    \"totalSpeedRmsDifference_mps\": %.12g,\n    \"vectorRmsDifference_mps\": %.12g,\n    \"wRmsDifference_mps\": %.12g,\n"
                    + "    \"horizontalSpeedRmsRelativeToInlet\": %.12g,\n    \"directionEligibleCount\": %d,\n    \"directionWeightSum_mps\": %.12g,\n    %s\n  }",
                    count, sumFine / count, sumCoarse / count, horizontalRms(), horizontalAbs / count, Math.sqrt(totalSquare / count), vectorRms(),
                    Math.sqrt(wSquare / count), horizontalRms() / inlet, angleCount, angleWeight, angle);
        }
    }

    private static Properties properties(Path path) throws IOException { Properties p = new Properties(); try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { p.load(r); } return p; }
    private static double parse(String value) throws IOException { try { double v = Double.parseDouble(value); finite(v); return v; } catch (RuntimeException ex) { throw new IOException("Missing/invalid numeric value", ex); } }
    private static int intValue(double v) throws IOException { if (v != Math.rint(v) || v < 0 || v > Integer.MAX_VALUE) throw new IOException("Invalid integer"); return (int) v; }
    private static void finite(double v) throws IOException { if (!Double.isFinite(v)) throw new IOException("Non-finite observed value"); }
    private static void same(String name, double a, double b, double tol) throws IOException { finite(a); finite(b); if (Math.abs(a - b) > tol) throw new IOException("Mismatch " + name + ": " + a + " / " + b); }
}
