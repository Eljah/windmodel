package solver.verified;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Reproducible 24-direction batch at a fixed 15 m mast height over DEM water.
 * Usage: MastBatch [--grid 48] [--parallel 6] [--root projectDir]
 *                 [--prepare-only] [--only 135] [--exclude 135]
 *                 [--runonly=0,15,30] [--end-time 1800]
 * Child JVMs use at most 700 MiB heap each; 1..8 children may run concurrently.
 * The default run contains all directions from 0 to 345 degrees, every 15 degrees.
 */
public final class MastBatch {
    private static final String DEM = "data/uslon/verkhny_uslon_dem_129.csv";
    private static final String CASES = "cases/uslon-mast15";
    private static final String RESULTS = "results/uslon-mast15";
    private static final String[] REQUIRED_OUTPUTS = {
            "case.properties", "metadata.properties", "slice.csv", "terrain.csv",
            "diagnostics.csv", "summary.json", "mast-water.csv", "mast-summary.json"};
    private static final Set<Process> CHILDREN = ConcurrentHashMap.newKeySet();
    private static final String MAST_HEADER = "ix,iy,x_m,y_m,latitude,longitude,terrain_m,z_m,agl_m,u_mps,v_mps,w_mps,speed_mps,pressure_m2ps2,horizontal_speed_mps,water_mask";

    private MastBatch() { }

    public static void main(String[] args) throws Exception {
        Options options = Options.parse(args);
        Path root = options.root.toAbsolutePath().normalize();
        Path terrain = root.resolve(DEM);
        if (!Files.isRegularFile(terrain)) throw new IOException("Missing real DEM: " + terrain);
        String demHash = sha256(terrain);
        String codeHash = codeFingerprint();
        String classpath = absoluteClasspath();
        Path java = Paths.get(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win") ? "java.exe" : "java");
        if (!Files.isRegularFile(java)) throw new IOException("Java executable not found: " + java);
        Files.createDirectories(root.resolve(CASES));
        Files.createDirectories(root.resolve(RESULTS));
        List<Job> jobs = new ArrayList<>();
        for (int direction = 0; direction < 360; direction += 15) {
            Job job = new Job(root, options.grid, direction, options.endTime, demHash, codeHash);
            if (!Files.exists(job.configPath) || !sameProperties(load(job.configPath), job.expected)) {
                writeCanonical(job.configPath, job.expected);
            }
            if ((options.only < 0 || options.only == direction)
                    && (options.runOnly == null || options.runOnly.contains(direction))
                    && !options.exclude.contains(direction)) jobs.add(job);
        }
        System.out.printf(Locale.ROOT, "Prepared 24 configurations: %dx%dx72, z=5..725 m, dz=10 m, mast z=60 m, t=%.3f s; selected %d; parallel=%d; child heap=700 MiB%n",
                options.grid, options.grid, options.endTime, jobs.size(), options.parallel);
        if (options.prepareOnly) return;

        Thread shutdown = new Thread(() -> {
            for (Process child : CHILDREN) child.destroy();
            for (Process child : CHILDREN) {
                try { if (!child.waitFor(3, TimeUnit.SECONDS)) child.destroyForcibly(); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); child.destroyForcibly(); }
            }
        }, "mast-batch-child-cleanup");
        Runtime.getRuntime().addShutdownHook(shutdown);
        ExecutorService executor = Executors.newFixedThreadPool(options.parallel);
        ExecutorCompletionService<Observed> completion = new ExecutorCompletionService<>(executor);
        List<Future<Observed>> futures = new ArrayList<>();
        Map<Integer, Observed> observed = new TreeMap<>();
        int failed = 0;
        try {
            for (Job job : jobs) futures.add(completion.submit(() -> run(job, java, classpath)));
            for (int i = 0; i < jobs.size(); i++) {
                Observed result = completion.take().get();
                observed.put(result.direction, result);
                if (result.stats == null) failed++;
                writeSummary(root.resolve(RESULTS).resolve("batch-summary.csv"), observed);
                System.out.printf(Locale.ROOT, "[%d/%d] from %03d: %s%s%n", i + 1, jobs.size(), result.direction,
                        result.status, result.error.isEmpty() ? "" : " — " + result.error);
            }
        } finally {
            for (Future<Observed> future : futures) if (!future.isDone()) future.cancel(true);
            executor.shutdownNow();
            for (Process child : CHILDREN) child.destroyForcibly();
            Runtime.getRuntime().removeShutdownHook(shutdown);
        }
        if (failed != 0) throw new IOException(failed + " observed case(s) failed; inspect batch-summary.csv and per-case run.log");
    }

    private static Observed run(Job job, Path java, String classpath) {
        Process child = null;
        long started = System.nanoTime();
        try {
            if (Files.isDirectory(job.output)) {
                try {
                    Stats stats = validateCompleted(job);
                    Path receipt = job.output.resolve("batch-complete.properties");
                    if (Files.exists(receipt)) {
                        Properties old = load(receipt);
                        requireEqual("batch config hash", job.configHash(), old.getProperty("config_sha256"));
                        requireEqual("batch solver code hash", job.codeHash, old.getProperty("code_sha256"));
                        requireEqual("batch terrain hash", job.demHash, old.getProperty("terrain_sha256"));
                    }
                    // A direct WindSimulation benchmark may have no batch receipt.
                    // Its COMPLETED marker, full config and all scientific outputs
                    // are still checked before it can be adopted.
                    writeReceipt(job);
                    refreshAllHashes(job.output);
                    return new Observed(job.direction, "RESUMED", stats, "", (System.nanoTime() - started) / 1e9);
                } catch (IOException invalidOrIncomplete) {
                    if (nonempty(job.output)) {
                        Path previous = job.root.resolve(RESULTS).resolve("_previous");
                        Files.createDirectories(previous);
                        Path destination = previous.resolve(String.format(Locale.ROOT, "d%03d-%d", job.direction, System.currentTimeMillis()));
                        Files.move(job.output, destination);
                        System.out.println("Preserved incomplete or mismatched output: " + destination);
                    }
                }
            }
            Files.createDirectories(job.output);
            List<String> command = Arrays.asList(java.toString(), "-Xms64m", "-Xmx700m",
                    "-XX:ActiveProcessorCount=1", "-Djava.awt.headless=true", "-cp", classpath,
                    "solver.verified.WindSimulation", job.configPath.toString());
            child = new ProcessBuilder(command).directory(job.root.toFile()).redirectErrorStream(true)
                    .redirectOutput(job.output.resolve("run.log").toFile()).start();
            CHILDREN.add(child);
            int exit = child.waitFor();
            CHILDREN.remove(child);
            if (exit != 0) throw new IOException("WindSimulation exited " + exit + "; see " + job.output.resolve("run.log"));
            refreshAllHashes(job.output);
            Stats stats = validateCompleted(job);
            gzipVolumeIfPresent(job.output);
            writeReceipt(job);
            refreshAllHashes(job.output);
            return new Observed(job.direction, "COMPLETED", stats, "", (System.nanoTime() - started) / 1e9);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            if (child != null && child.isAlive()) child.destroyForcibly();
            if (child != null) CHILDREN.remove(child);
            return new Observed(job.direction, "FAILED", null, ex.toString(), (System.nanoTime() - started) / 1e9);
        }
    }

    private static Stats validateCompleted(Job job) throws IOException {
        if (!Files.isRegularFile(job.output.resolve("COMPLETED"))) throw new IOException("No COMPLETED marker");
        Properties completed = load(job.output.resolve("COMPLETED"));
        requireEqual("completion case", job.expected.getProperty("case_name"), completed.getProperty("case"));
        same("completion time", job.endTime, number(completed, "time_s"), 1e-6);
        for (String filename : REQUIRED_OUTPUTS) {
            Path path = job.output.resolve(filename);
            if (!Files.isRegularFile(path) || Files.size(path) == 0) throw new IOException("Missing/empty output " + filename);
        }
        if (!sameProperties(load(job.output.resolve("case.properties")), job.expected)) throw new IOException("Output case.properties differs from requested configuration");
        verifyOutputHashes(job.output);
        Properties meta = load(job.output.resolve("metadata.properties"));
        requireEqual("terrain hash", job.demHash, meta.getProperty("terrain_sha256"));
        same("nx", job.grid, number(meta, "nx"), 0); same("ny", job.grid, number(meta, "ny"), 0);
        same("nz", 72, number(meta, "nz"), 0); same("dx", 10000.0 / job.grid, number(meta, "dx_m"), 1e-8);
        same("dy", 10000.0 / job.grid, number(meta, "dy_m"), 1e-8); same("dz", 10, number(meta, "dz_m"), 1e-9);
        same("z_min", 5, number(meta, "z_min_m"), 1e-9); same("z_max", 725, number(meta, "z_max_m"), 1e-9);
        same("time", job.endTime, number(meta, "time_s"), 1e-6); same("inlet speed", 10, number(meta, "wind_speed_mps"), 1e-9);
        same("wind direction", job.direction, number(meta, "wind_from_deg"), 1e-9);
        same("slice AGL", 15, number(meta, "slice_agl_m"), 1e-9); same("mast height", 15, number(meta, "mast_height_m"), 1e-9);
        same("water level", 45, number(meta, "water_level_m"), 1e-9); same("mast plane", 60, number(meta, "mast_plane_z_m"), 1e-9);
        same("water mask threshold", 45.5, number(meta, "water_mask_max_terrain_m"), 1e-9);
        same("centre latitude", 55.775824, number(meta, "center_lat"), 2e-9);
        same("centre longitude", 48.969630, number(meta, "center_lon"), 2e-9);
        Stats stats = readWater(job.output.resolve("mast-water.csv"), job.grid);
        Map<String, Double> last = lastDiagnostics(job.output.resolve("diagnostics.csv"));
        same("last diagnostic time", job.endTime, required(last, "time_s"), 1e-6);
        stats.time = number(meta, "time_s"); stats.steps = number(meta, "steps"); stats.solverWall = number(meta, "wall_time_s");
        stats.divRms = required(last, "div_rms_s1"); stats.massImbalance = required(last, "mass_imbalance_fraction");
        stats.pressureResidual = required(last, "poisson_rel_residual"); stats.maxCfl = required(last, "cfl");
        return stats;
    }

    private static Stats readWater(Path path, int grid) throws IOException {
        Stats s = new Stats();
        boolean[] seen = new boolean[grid * grid], water = new boolean[grid * grid];
        int count = 0;
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            if (!MAST_HEADER.equals(reader.readLine())) throw new IOException("Unexpected mast-water.csv header");
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                String[] a = line.split(",", -1);
                if (a.length != 16) throw new IOException("Expected 16 mast-water.csv fields");
                int ix, iy, mask;
                double[] v = new double[13];
                try {
                    ix = Integer.parseInt(a[0]); iy = Integer.parseInt(a[1]); mask = Integer.parseInt(a[15]);
                    for (int k = 0; k < v.length; k++) v[k] = Double.parseDouble(a[k + 2]);
                } catch (NumberFormatException ex) { throw new IOException("Malformed mast-water.csv number", ex); }
                if (ix < 0 || iy < 0 || ix >= grid || iy >= grid || (mask != 0 && mask != 1)) throw new IOException("Invalid mast-water index or mask");
                int id = iy * grid + ix;
                if (seen[id]) throw new IOException("Duplicate mast-water node");
                seen[id] = true; count++;
                for (int k = 0; k <= 6; k++) finite("mast geometry", v[k]);
                same("mast x", (ix + .5) * 10000 / grid - 5000, v[0], 1e-6);
                same("mast y", (iy + .5) * 10000 / grid - 5000, v[1], 1e-6);
                same("mast z", 60, v[5], 1e-9); same("mast AGL", 60 - v[4], v[6], 1e-6);
                if (mask == 1) {
                    for (double value : v) finite("water field", value);
                    if (v[4] > 45.5 + 1e-8) throw new IOException("Water mask contains terrain above threshold");
                    same("water horizontal speed", Math.hypot(v[7], v[8]), v[12], 1e-7);
                    same("water total speed", Math.hypot(Math.hypot(v[7], v[8]), v[9]), v[10], 1e-7);
                    water[id] = true; s.waterCount++; s.sumSpeed += v[12];
                    s.minSpeed = Math.min(s.minSpeed, v[12]); s.maxSpeed = Math.max(s.maxSpeed, v[12]);
                    s.minW = Math.min(s.minW, v[9]); s.maxW = Math.max(s.maxW, v[9]);
                } else {
                    for (int k = 7; k < v.length; k++) if (Double.isInfinite(v[k])) throw new IOException("Infinite non-water field value");
                }
            }
        }
        if (count != grid * grid || s.waterCount == 0) throw new IOException("Incomplete mast grid or empty water mask");
        boolean[] reached = new boolean[water.length];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int i = 0; i < water.length; i++) if (water[i]) { reached[i] = true; queue.add(i); break; }
        int connected = 0;
        while (!queue.isEmpty()) {
            int id = queue.remove(); connected++; int x = id % grid, y = id / grid;
            for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int xx = x + d[0], yy = y + d[1];
                if (xx >= 0 && yy >= 0 && xx < grid && yy < grid) {
                    int next = yy * grid + xx;
                    if (water[next] && !reached[next]) { reached[next] = true; queue.add(next); }
                }
            }
        }
        if (connected != s.waterCount) throw new IOException("Water mask is not one 4-connected component");
        s.meanSpeed = s.sumSpeed / s.waterCount;
        finite("water mean speed", s.meanSpeed);
        s.areaKm2 = s.waterCount * Math.pow(10000.0 / grid, 2) / 1e6;
        return s;
    }

    private static Map<String, Double> lastDiagnostics(Path path) throws IOException {
        String header, last = null;
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            header = reader.readLine(); String line;
            while ((line = reader.readLine()) != null) if (!line.trim().isEmpty()) last = line;
        }
        if (header == null || last == null) throw new IOException("No diagnostic observations");
        String[] names = header.split(","), values = last.split(",", -1);
        if (names.length != values.length) throw new IOException("Malformed final diagnostics row");
        Map<String, Double> result = new HashMap<>();
        try {
            for (int i = 0; i < names.length; i++) {
                double value = Double.parseDouble(values[i]); finite("diagnostics", value); result.put(names[i], value);
            }
        } catch (NumberFormatException ex) { throw new IOException("Malformed diagnostics number", ex); }
        return result;
    }

    private static void verifyOutputHashes(Path output) throws IOException {
        Map<String, String> expected = new HashMap<>();
        for (String line : Files.readAllLines(output.resolve("SHA256SUMS.txt"), StandardCharsets.UTF_8)) {
            if (line.length() >= 67 && line.substring(0, 64).matches("[0-9a-fA-F]{64}") && line.substring(64, 66).equals("  ")) {
                expected.put(line.substring(66), line.substring(0, 64));
            }
        }
        // run.log is still open when WindSimulation writes its manifest and is
        // intentionally excluded. All scientific outputs listed here are closed.
        for (String filename : REQUIRED_OUTPUTS) requireEqual("SHA256 " + filename, sha256(output.resolve(filename)), expected.get(filename));
    }

    private static void gzipVolumeIfPresent(Path output) throws IOException {
        Path vtk = output.resolve("volume.vtk");
        if (!Files.exists(vtk)) return;
        Path temporary = output.resolve("volume.vtk.gz.tmp"), compressed = output.resolve("volume.vtk.gz");
        String originalHash = sha256(vtk);
        try (InputStream in = Files.newInputStream(vtk); OutputStream out = new GZIPOutputStream(Files.newOutputStream(temporary))) { in.transferTo(out); }
        try (InputStream in = new GZIPInputStream(Files.newInputStream(temporary))) { requireEqual("compressed VTK round trip", originalHash, sha256(in)); }
        Files.move(temporary, compressed, StandardCopyOption.REPLACE_EXISTING);
        Path manifest = output.resolve("SHA256SUMS.txt");
        List<String> lines = Files.readAllLines(manifest, StandardCharsets.UTF_8).stream()
                .filter(line -> !line.endsWith("  volume.vtk") && !line.endsWith("  volume.vtk.gz")).collect(Collectors.toList());
        lines.add(sha256(compressed) + "  volume.vtk.gz");
        Files.write(manifest, lines, StandardCharsets.UTF_8);
        Files.delete(vtk);
    }

    private static void writeReceipt(Job job) throws IOException {
        Properties p = new Properties(); p.setProperty("config_sha256", job.configHash());
        p.setProperty("terrain_sha256", job.demHash); p.setProperty("code_sha256", job.codeHash);
        p.setProperty("validated_at_utc", Instant.now().toString());
        writeCanonical(job.output.resolve("batch-complete.properties"), p);
    }

    /** Called only after the child exited, so run.log and COMPLETED are final. */
    private static void refreshAllHashes(Path output) throws IOException {
        List<Path> files;
        try (Stream<Path> entries = Files.list(output)) {
            files = entries.filter(Files::isRegularFile)
                    .filter(p -> !p.getFileName().toString().equals("SHA256SUMS.txt")
                            && !p.getFileName().toString().endsWith(".tmp"))
                    .sorted().collect(Collectors.toList());
        }
        Path tmp = output.resolve("SHA256SUMS.txt.tmp");
        try (BufferedWriter out = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            for (Path file : files) { out.write(sha256(file) + "  " + file.getFileName()); out.newLine(); }
        }
        Files.move(tmp, output.resolve("SHA256SUMS.txt"), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void writeSummary(Path path, Map<Integer, Observed> observed) throws IOException {
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        try (BufferedWriter out = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            out.write("wind_from_deg,status,time_s,steps,water_cells,dem_water_area_km2,horizontal_speed_min_mps,horizontal_speed_mean_mps,horizontal_speed_max_mps,w_min_mps,w_max_mps,div_rms_s1,mass_imbalance_fraction,pressure_relative_residual,last_cfl,solver_wall_time_s,batch_case_wall_time_s,error\n");
            for (Observed row : observed.values()) {
                out.write(row.direction + "," + row.status + ",");
                if (row.stats == null) out.write(",".repeat(14));
                else {
                    Stats s = row.stats;
                    out.write(String.format(Locale.ROOT, "%.9f,%.0f,%d,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.12e,%.12e,%.12e,%.9f,%.6f,",
                            s.time, s.steps, s.waterCount, s.areaKm2, s.minSpeed, s.meanSpeed, s.maxSpeed,
                            s.minW, s.maxW, s.divRms, s.massImbalance, s.pressureResidual, s.maxCfl, s.solverWall));
                }
                out.write(String.format(Locale.ROOT, "%.6f,%s%n", row.batchWall, csv(row.error)));
            }
        }
        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
    }

    private static final class Job {
        final Path root, configPath, output; final int grid, direction; final double endTime;
        final String demHash, codeHash; final Properties expected = new Properties();
        Job(Path root, int grid, int direction, double endTime, String demHash, String codeHash) {
            this.root = root; this.grid = grid; this.direction = direction; this.endTime = endTime; this.demHash = demHash; this.codeHash = codeHash;
            String suffix = String.format(Locale.ROOT, "%03d", direction);
            configPath = root.resolve(CASES).resolve("from-" + suffix + ".properties"); output = root.resolve(RESULTS).resolve("d" + suffix);
            String[][] pairs = {{"case_name", "uslon-mast15-from-" + suffix}, {"terrain_csv", DEM}, {"output", RESULTS + "/d" + suffix},
                    {"nx", "" + grid}, {"ny", "" + grid}, {"nz", "72"}, {"length_x_m", "10000"}, {"length_y_m", "10000"},
                    {"z_min_m", "5"}, {"z_max_m", "725"}, {"wind_speed_mps", "10"}, {"wind_from_deg", "" + direction},
                    {"nu_m2ps", "0.45"}, {"density_kgpm3", "1.225"}, {"end_time_s", cleanNumber(endTime)}, {"dt_max_s", "4"},
                    {"cfl", "0.45"}, {"pressure_relative_tolerance", "1e-7"}, {"pressure_max_iterations", "1000"},
                    {"max_steps", "10000"}, {"output_every", "25"}, {"slice_agl_m", "15"}, {"mast_height_m", "15"},
                    {"water_level_m", "45"}, {"water_mask_max_terrain_m", "45.5"}, {"export_volume", "false"}, {"render_results", "false"}};
            for (String[] pair : pairs) expected.setProperty(pair[0], pair[1]);
        }
        String configHash() throws IOException { return sha256(new java.io.ByteArrayInputStream(canonical(expected).getBytes(StandardCharsets.UTF_8))); }
    }

    private static final class Options {
        int grid = 48, parallel = 6, only = -1; double endTime = 1800; boolean prepareOnly; Path root = Paths.get("");
        Set<Integer> runOnly; final Set<Integer> exclude = new java.util.HashSet<>();
        static Options parse(String[] args) {
            Options o = new Options();
            for (int i = 0; i < args.length; i++) {
                String key = args[i];
                if (key.equals("--prepare-only")) { o.prepareOnly = true; continue; }
                if (key.startsWith("--runonly=")) { o.runOnly = directions(key.substring(10)); continue; }
                if (key.startsWith("--exclude=")) { o.exclude.addAll(directions(key.substring(10))); continue; }
                if (i + 1 == args.length) throw new IllegalArgumentException("Missing value after " + key);
                String value = args[++i];
                switch (key) {
                    case "--grid": o.grid = Integer.parseInt(value); break;
                    case "--parallel": o.parallel = Integer.parseInt(value); break;
                    case "--only": o.only = Integer.parseInt(value); break;
                    case "--runonly": o.runOnly = directions(value); break;
                    case "--exclude": o.exclude.addAll(directions(value)); break;
                    case "--end-time": o.endTime = Double.parseDouble(value); break;
                    case "--root": o.root = Paths.get(value); break;
                    default: throw new IllegalArgumentException("Unknown option " + key);
                }
            }
            if (o.grid < 4 || o.grid > 128 || o.parallel < 1 || o.parallel > 8
                    || !Double.isFinite(o.endTime) || o.endTime <= 0 || o.endTime > 1800
                    || (o.only != -1 && (o.only < 0 || o.only >= 360 || o.only % 15 != 0))) {
                throw new IllegalArgumentException("Use grid 4..128, parallel 1..8, end-time (0,1800], only 0..345 in 15 degree increments");
            }
            return o;
        }
        private static Set<Integer> directions(String text) {
            Set<Integer> result = new java.util.HashSet<>();
            for (String item : text.split(",", -1)) {
                int value = Integer.parseInt(item.trim());
                if (value < 0 || value >= 360 || value % 15 != 0) throw new IllegalArgumentException("Directions must be 0..345 in 15 degree increments");
                result.add(value);
            }
            return result;
        }
    }

    private static final class Stats {
        int waterCount; double sumSpeed, meanSpeed, areaKm2, time, steps, solverWall, divRms, massImbalance, pressureResidual, maxCfl;
        double minSpeed = Double.POSITIVE_INFINITY, maxSpeed = Double.NEGATIVE_INFINITY;
        double minW = Double.POSITIVE_INFINITY, maxW = Double.NEGATIVE_INFINITY;
    }
    private static final class Observed {
        final int direction; final String status, error; final Stats stats; final double batchWall;
        Observed(int direction, String status, Stats stats, String error, double batchWall) {
            this.direction = direction; this.status = status; this.stats = stats; this.error = error; this.batchWall = batchWall;
        }
    }

    private static Properties load(Path path) throws IOException {
        Properties p = new Properties(); try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { p.load(r); } return p;
    }
    private static String canonical(Properties p) {
        StringBuilder b = new StringBuilder(); for (String key : new java.util.TreeSet<>(p.stringPropertyNames())) b.append(key).append('=').append(p.getProperty(key)).append('\n'); return b.toString();
    }
    private static void writeCanonical(Path path, Properties p) throws IOException { Files.write(path, canonical(p).getBytes(StandardCharsets.UTF_8)); }
    private static boolean sameProperties(Properties a, Properties b) { return a.equals(b); }
    private static String cleanNumber(double value) { return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value); }
    private static String csv(String value) { return "\"" + value.replace("\"", "\"\"").replace('\n', ' ').replace('\r', ' ') + "\""; }
    private static boolean nonempty(Path path) throws IOException { try (Stream<Path> entries = Files.list(path)) { return entries.findAny().isPresent(); } }
    private static void finite(String what, double value) throws IOException { if (!Double.isFinite(value)) throw new IOException("Non-finite " + what); }
    private static void same(String what, double a, double b, double tolerance) throws IOException { finite(what, a); finite(what, b); if (Math.abs(a - b) > tolerance) throw new IOException("Mismatched " + what + ": " + a + " / " + b); }
    private static double number(Properties p, String key) throws IOException {
        try { double v = Double.parseDouble(p.getProperty(key)); finite(key, v); return v; }
        catch (RuntimeException ex) { throw new IOException("Missing/invalid numeric property " + key, ex); }
    }
    private static double required(Map<String, Double> m, String key) throws IOException { Double v = m.get(key); if (v == null) throw new IOException("Missing diagnostic " + key); return v; }
    private static void requireEqual(String what, String a, String b) throws IOException { if (a == null || !a.equals(b)) throw new IOException("Mismatched " + what); }
    private static String sha256(Path path) throws IOException { try (InputStream in = Files.newInputStream(path)) { return sha256(in); } }
    private static String sha256(InputStream in) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256"); byte[] buffer = new byte[65536]; int n;
            while ((n = in.read(buffer)) != -1) md.update(buffer, 0, n);
            StringBuilder text = new StringBuilder(); for (byte value : md.digest()) text.append(String.format(Locale.ROOT, "%02x", value & 255)); return text.toString();
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IOException(ex); }
    }
    private static String codeFingerprint() throws IOException {
        StringBuilder text = new StringBuilder();
        for (String name : new String[] {"WindSimulation", "MacSolver", "MacSolver$Face", "SimulationConfig", "Terrain", "Terrain$Node"}) {
            try (InputStream in = MastBatch.class.getResourceAsStream("/solver/verified/" + name + ".class")) {
                if (in == null) throw new IOException("Missing compiled solver class " + name);
                text.append(name).append(':').append(sha256(in)).append('\n');
            }
        }
        return sha256(new java.io.ByteArrayInputStream(text.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private static String absoluteClasspath() {
        Path current = Paths.get("").toAbsolutePath();
        return Arrays.stream(System.getProperty("java.class.path").split(java.util.regex.Pattern.quote(java.io.File.pathSeparator), -1))
                .map(entry -> current.resolve(entry.isEmpty() ? "." : entry).normalize().toString())
                .collect(Collectors.joining(java.io.File.pathSeparator));
    }
}
