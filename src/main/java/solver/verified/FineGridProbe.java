package solver.verified;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Reader;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * An explicitly diagnostic constructor/initialization/few-step benchmark.
 * The case's end time remains its physical upper bound, not a claim about the
 * duration reached by a short probe. No ordinary COMPLETED marker is produced.
 */
public final class FineGridProbe {
    private FineGridProbe() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || "--help".equals(args[0])) {
            usage();
            return;
        }
        Path casePath = Path.of(args[0]);
        Path output = null;
        int requestedSteps = -1;
        boolean constructOnly = false;
        boolean export = false;
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--steps":
                    requestedSteps = Integer.parseInt(value(args, ++i));
                    break;
                case "--output":
                    output = Path.of(value(args, ++i));
                    break;
                case "--construct-only":
                    constructOnly = true;
                    break;
                case "--export":
                    export = true;
                    break;
                default:
                    throw new IllegalArgumentException("Unknown argument: " + args[i]);
            }
        }
        if (output == null || requestedSteps < 0) {
            throw new IllegalArgumentException("Required: CASE.properties --steps N --output DIR; N must be nonnegative");
        }
        if (constructOnly && export) {
            throw new IllegalArgumentException("--export requires an initialized field and cannot accompany --construct-only");
        }
        Files.createDirectories(output);
        for (String name : new String[]{"probe-report.json", "PROBE_COMPLETED", "summary.json", "COMPLETED"}) {
            if (Files.exists(output.resolve(name))) {
                throw new IOException("Refusing to overwrite an existing probe or scenario: " + output.resolve(name));
            }
        }
        SimulationConfig config = SimulationConfig.load(casePath);
        Path copiedCase = output.resolve("case.properties");
        if (!casePath.toAbsolutePath().normalize().equals(copiedCase.toAbsolutePath().normalize())) {
            Files.copy(casePath, copiedCase, StandardCopyOption.REPLACE_EXISTING);
        }
        Probe probe = new Probe(config, casePath, output, requestedSteps, constructOnly, export);
        try {
            probe.mark("before_terrain_load");
            Terrain terrain = Terrain.load(Path.of(config.terrainFile));
            probe.mark("terrain_loaded");
            probe.mark("before_constructor");
            probe.solver = new MacSolver(config, terrain);
            probe.mark("constructed");
            if (!constructOnly) {
                probe.mark("before_initialize");
                probe.solver.initialize();
                probe.initialized = true;
                probe.mark("initialized");
                for (int i = 0; i < requestedSteps && probe.solver.time < config.endTime - 1e-9; i++) {
                    if (probe.solver.step >= config.maxSteps) {
                        throw new ArithmeticException("Case maximum steps reached during diagnostic probe");
                    }
                    probe.mark("before_step_" + (i + 1));
                    double dt = Math.min(probe.solver.stableDt(), config.endTime - probe.solver.time);
                    probe.solver.advance(dt);
                    probe.mark("step_" + probe.solver.step);
                }
                probe.mark("before_final_diagnostics");
                probe.finalDiagnostics = probe.solver.diagnostics();
                probe.mark("final_diagnostics");
                if (export) {
                    probe.mark("before_export");
                    probe.solver.releaseTransientBuffersForExport();
                    System.gc();
                    probe.mark("export_working_storage_released");
                    WindSimulation.writeOutputs(probe.solver, output, probe.elapsedSeconds());
                    probe.labelExport();
                    probe.mark("exported");
                }
            }
            probe.status = "succeeded";
            probe.mark("probe_completed");
            String marker = "execution_kind=diagnostic_probe\n"
                    + "construct_only=" + constructOnly + "\n"
                    + "requested_probe_steps=" + requestedSteps + "\n"
                    + "actual_steps=" + probe.actualSteps() + "\n"
                    + "actual_physical_time_s=" + probe.actualTime() + "\n"
                    + "case_requested_end_time_s=" + config.endTime + "\n"
                    + "full_case_time_reached=" + probe.fullCaseTimeReached() + "\n";
            Files.writeString(output.resolve("PROBE_COMPLETED"), marker, StandardCharsets.UTF_8);
            System.out.printf(Locale.ROOT,
                    "PROBE ONLY completed: %d steps, physical time %.9f s; case end time %.9f s; full case time reached=%s%n",
                    probe.actualSteps(), probe.actualTime(), config.endTime, probe.fullCaseTimeReached());
            System.out.flush();
        } catch (Throwable error) {
            probe.status = "failed";
            probe.failure = error.getClass().getName() + ": " + String.valueOf(error.getMessage());
            try {
                probe.mark("probe_failed");
                try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(output.resolve("probe-error.txt"), StandardCharsets.UTF_8))) {
                    error.printStackTrace(writer);
                }
            } catch (Throwable reportError) {
                System.err.println("Could not save failure report: " + reportError);
                System.err.flush();
            }
            if (error instanceof Exception) throw (Exception) error;
            if (error instanceof Error) throw (Error) error;
            throw new RuntimeException(error);
        }
    }

    private static String value(String[] args, int index) {
        if (index >= args.length) throw new IllegalArgumentException("Missing option value");
        return args[index];
    }

    private static void usage() {
        System.out.println("FineGridProbe CASE.properties --steps N --output DIR [--construct-only] [--export]");
        System.out.println("Records allocation, initialization and N actual nonlinear time steps; it does not imply the full case duration was reached.");
        System.out.println("--construct-only allocates the solver without projection or timestepping; --export writes only the actual initialized probe state.");
    }

    private static final class Probe {
        final SimulationConfig config;
        final Path casePath;
        final Path output;
        final int requestedSteps;
        final boolean constructOnly;
        final boolean export;
        final long started = System.nanoTime();
        long previous = started;
        long peakObservedHeapBytes;
        final List<Snapshot> phases = new ArrayList<>();
        MacSolver solver;
        boolean initialized;
        String status = "running";
        String failure;
        double[] finalDiagnostics;

        Probe(SimulationConfig config, Path casePath, Path output, int requestedSteps,
              boolean constructOnly, boolean export) {
            this.config = config;
            this.casePath = casePath;
            this.output = output;
            this.requestedSteps = requestedSteps;
            this.constructOnly = constructOnly;
            this.export = export;
        }

        double elapsedSeconds() { return (System.nanoTime() - started) * 1e-9; }
        int actualSteps() { return solver == null ? 0 : solver.step; }
        double actualTime() { return solver == null ? 0.0 : solver.time; }
        boolean fullCaseTimeReached() { return initialized && actualTime() >= config.endTime - 1e-9; }

        void mark(String phase) throws IOException {
            long now = System.nanoTime();
            Runtime runtime = Runtime.getRuntime();
            long heapUsed = runtime.totalMemory() - runtime.freeMemory();
            peakObservedHeapBytes = Math.max(peakObservedHeapBytes, heapUsed);
            Snapshot snapshot = new Snapshot(phase, (now-started)*1e-9, (now-previous)*1e-9,
                    heapUsed, runtime.totalMemory(), runtime.maxMemory(), actualSteps(), actualTime(),
                    initialized ? solver.lastDt : Double.NaN,
                    initialized ? solver.lastCfl : Double.NaN,
                    initialized ? solver.lastPressureIterations : 0,
                    initialized ? solver.lastPressureResidual : Double.NaN);
            previous = now;
            phases.add(snapshot);
            System.out.printf(Locale.ROOT,
                    "PROBE phase=%s elapsed=%.3f s phase_time=%.3f s heap_used=%.3f GiB heap_committed=%.3f GiB heap_max=%.3f GiB steps=%d physical_t=%.9f s dt=%.9f CFL=%.9f pressure_iter=%d pressure_residual=%.3e%n",
                    phase, snapshot.elapsed, snapshot.phaseTime, heapUsed/1073741824.0,
                    snapshot.heapCommitted/1073741824.0, snapshot.heapMax/1073741824.0,
                    snapshot.steps, snapshot.physicalTime, snapshot.dt, snapshot.cfl,
                    snapshot.pressureIterations, snapshot.pressureResidual);
            System.out.flush();
            writeReport();
        }

        void labelExport() throws IOException {
            Path metadataPath = output.resolve("metadata.properties");
            Properties metadata = new Properties();
            try (Reader reader = Files.newBufferedReader(metadataPath, StandardCharsets.UTF_8)) {
                metadata.load(reader);
            }
            metadata.setProperty("execution_kind", "diagnostic_probe");
            metadata.setProperty("source_phase", "FineGridProbe after " + actualSteps() + " actual nonlinear steps");
            metadata.setProperty("probe_requested_steps", Integer.toString(requestedSteps));
            metadata.setProperty("actual_physical_time_s", Double.toString(actualTime()));
            metadata.setProperty("case_requested_end_time_s", Double.toString(config.endTime));
            metadata.setProperty("full_case_time_reached", Boolean.toString(fullCaseTimeReached()));
            metadata.setProperty("initialization_complete", Boolean.toString(initialized));
            try (BufferedWriter writer = Files.newBufferedWriter(metadataPath, StandardCharsets.UTF_8)) {
                metadata.store(writer, "DIAGNOSTIC PROBE: actual physical time is authoritative; not a completed requested duration");
            }
            Path summaryPath = output.resolve("summary.json");
            String summary = Files.readString(summaryPath, StandardCharsets.UTF_8).trim();
            if (!summary.endsWith("}")) throw new IOException("Unexpected exported summary format");
            String extra = ",\n  \"execution_kind\": \"diagnostic_probe\",\n"
                    + "  \"actual_physical_time_s\": " + number(actualTime()) + ",\n"
                    + "  \"case_requested_end_time_s\": " + number(config.endTime) + ",\n"
                    + "  \"full_case_time_reached\": " + fullCaseTimeReached() + "\n}\n";
            Files.writeString(summaryPath, summary.substring(0, summary.length()-1).stripTrailing() + extra, StandardCharsets.UTF_8);
        }

        void writeReport() throws IOException {
            StringBuilder json = new StringBuilder(4096 + phases.size()*512);
            json.append("{\n  \"execution_kind\":\"diagnostic_probe\",\n")
                .append("  \"status\":").append(quote(status)).append(",\n")
                .append("  \"case_file\":").append(quote(casePath.toAbsolutePath().normalize().toString())).append(",\n")
                .append("  \"case_name\":").append(quote(config.caseName)).append(",\n")
                .append("  \"grid\":[").append(config.nx).append(',').append(config.ny).append(',').append(config.nz).append("],\n")
                .append("  \"spacing_m\":[").append(number(config.lengthX/config.nx)).append(',')
                .append(number(config.lengthY/config.ny)).append(',').append(number((config.zMax-config.zMin)/config.nz)).append("],\n")
                .append("  \"wind_from_deg\":").append(number(config.windFromDegrees)).append(",\n")
                .append("  \"requested_probe_steps\":").append(requestedSteps).append(",\n")
                .append("  \"actual_steps\":").append(actualSteps()).append(",\n")
                .append("  \"actual_physical_time_s\":").append(number(actualTime())).append(",\n")
                .append("  \"case_requested_end_time_s\":").append(number(config.endTime)).append(",\n")
                .append("  \"full_case_time_reached\":").append(fullCaseTimeReached()).append(",\n")
                .append("  \"construct_only\":").append(constructOnly).append(",\n")
                .append("  \"initialization_complete\":").append(initialized).append(",\n")
                .append("  \"export_requested\":").append(export).append(",\n")
                .append("  \"elapsed_wall_s\":").append(number(elapsedSeconds())).append(",\n")
                .append("  \"peak_heap_used_observed_at_phase_boundaries_bytes\":").append(peakObservedHeapBytes).append(",\n")
                .append("  \"memory_note\":\"Heap samples are not RSS and phase-boundary maxima are not a continuously sampled peak\",\n")
                .append("  \"last_dt_s\":").append(number(initialized ? solver.lastDt : Double.NaN)).append(",\n")
                .append("  \"last_cfl\":").append(number(initialized ? solver.lastCfl : Double.NaN)).append(",\n")
                .append("  \"pressure_relative_residual\":").append(number(initialized ? solver.lastPressureResidual : Double.NaN)).append(",\n")
                .append("  \"pressure_iterations\":").append(initialized ? solver.lastPressureIterations : 0).append(",\n")
                .append("  \"pressure_relative_tolerance\":").append(number(config.pressureTolerance)).append(",\n")
                .append("  \"final_diagnostics\":");
            if (finalDiagnostics == null) json.append("null");
            else json.append("{\"divergence_rms_s1\":").append(number(finalDiagnostics[0]))
                    .append(",\"divergence_max_s1\":").append(number(finalDiagnostics[1]))
                    .append(",\"max_centre_speed_mps\":").append(number(finalDiagnostics[2]))
                    .append(",\"kinetic_energy_j\":").append(number(finalDiagnostics[3]))
                    .append(",\"relative_net_boundary_flux\":").append(number(finalDiagnostics[4])).append('}');
            long gcCount = 0, gcMillis = 0;
            for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
                if (gc.getCollectionCount() >= 0) gcCount += gc.getCollectionCount();
                if (gc.getCollectionTime() >= 0) gcMillis += gc.getCollectionTime();
            }
            json.append(",\n  \"gc_collection_count\":").append(gcCount)
                .append(",\n  \"gc_collection_time_ms\":").append(gcMillis)
                .append(",\n  \"wind_system_properties\":{");
            boolean comma = false;
            for (String name : System.getProperties().stringPropertyNames()) {
                if (!name.startsWith("wind.")) continue;
                if (comma) json.append(',');
                comma = true;
                json.append(quote(name)).append(':').append(quote(System.getProperty(name)));
            }
            json.append("},\n  \"failure\":").append(failure == null ? "null" : quote(failure))
                .append(",\n  \"phases\":[\n");
            for (int i = 0; i < phases.size(); i++) {
                if (i > 0) json.append(",\n");
                Snapshot p = phases.get(i);
                json.append("    {\"phase\":").append(quote(p.phase))
                    .append(",\"elapsed_wall_s\":").append(number(p.elapsed))
                    .append(",\"phase_wall_s\":").append(number(p.phaseTime))
                    .append(",\"heap_used_bytes\":").append(p.heapUsed)
                    .append(",\"heap_committed_bytes\":").append(p.heapCommitted)
                    .append(",\"heap_max_bytes\":").append(p.heapMax)
                    .append(",\"steps\":").append(p.steps)
                    .append(",\"actual_physical_time_s\":").append(number(p.physicalTime))
                    .append(",\"dt_s\":").append(number(p.dt))
                    .append(",\"cfl\":").append(number(p.cfl))
                    .append(",\"pressure_iterations\":").append(p.pressureIterations)
                    .append(",\"pressure_relative_residual\":").append(number(p.pressureResidual)).append('}');
            }
            json.append("\n  ]\n}\n");
            Path temporary = output.resolve("probe-report.json.part");
            Files.writeString(temporary, json, StandardCharsets.UTF_8);
            Files.move(temporary, output.resolve("probe-report.json"), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String number(double value) {
        return Double.isFinite(value) ? Double.toString(value) : "null";
    }

    private static String quote(String value) {
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': result.append("\\\""); break;
                case '\\': result.append("\\\\"); break;
                case '\n': result.append("\\n"); break;
                case '\r': result.append("\\r"); break;
                case '\t': result.append("\\t"); break;
                default:
                    if (c < 32) result.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else result.append(c);
            }
        }
        return result.append('"').toString();
    }

    private static final class Snapshot {
        final String phase;
        final double elapsed, phaseTime, physicalTime, dt, cfl, pressureResidual;
        final long heapUsed, heapCommitted, heapMax;
        final int steps, pressureIterations;

        Snapshot(String phase, double elapsed, double phaseTime, long heapUsed,
                 long heapCommitted, long heapMax, int steps, double physicalTime,
                 double dt, double cfl, int pressureIterations, double pressureResidual) {
            this.phase = phase;
            this.elapsed = elapsed;
            this.phaseTime = phaseTime;
            this.heapUsed = heapUsed;
            this.heapCommitted = heapCommitted;
            this.heapMax = heapMax;
            this.steps = steps;
            this.physicalTime = physicalTime;
            this.dt = dt;
            this.cfl = cfl;
            this.pressureIterations = pressureIterations;
            this.pressureResidual = pressureResidual;
        }
    }
}
