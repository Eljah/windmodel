package solver.verified;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * Allocation preflight for the current double-precision MacSolver.
 * This class does not allocate a grid or load its terrain.
 *
 * The payload is an exact upper bound for the solver's primitive arrays,
 * taking every cell to be fluid. Each array additionally receives a
 * conservative 64-byte header allowance and 8-byte size alignment.
 * The required heap adds 20% and 256 MiB for other objects, input and output.
 * This is a capacity estimate, not a guarantee about operating-system RAM,
 * concurrent processes, runtime duration or arbitrary-sized input files.
 * Update this accounting whenever MacSolver's storage layout changes.
 */
public final class GridResources {
    public static final long MAX_ARRAY_LENGTH = Integer.MAX_VALUE - 8L;
    public static final long MIB = 1024L * 1024L;
    public static final long GIB = 1024L * MIB;
    private static final long ARRAY_HEADER_ALLOWANCE = 64L;
    private static final long FIXED_HEAP_RESERVE = 256L * MIB;

    private GridResources() { }

    /** Checks products before MacSolver performs any int multiplication. */
    public static void validateDimensions(int nx, int ny, int nz) {
        dimensions(nx, ny, nz);
    }

    public static Estimate estimate(SimulationConfig config) {
        Dimensions d = dimensions(config.nx, config.ny, config.nz);
        long payload = 0;
        long arrays = 0;
        // ground: double[nx*ny].
        payload += 8L * d.horizontalCells;
        arrays += arrayBytes(d.horizontalCells, 8);
        // fluid: boolean[N]; active: int[N] in the all-fluid upper bound.
        payload += 5L * d.cells;
        arrays += arrayBytes(d.cells, 1) + arrayBytes(d.cells, 4);
        // pressure, rhs, residual, direction, preconditioned, product,
        // diagonal and inverseLineDiagonal: eight double[N] arrays.
        payload += 64L * d.cells;
        arrays += 8L * arrayBytes(d.cells, 8);
        // xm, xp, ym, yp, zm, zp: six int[N] neighbour arrays.
        payload += 24L * d.cells;
        arrays += 6L * arrayBytes(d.cells, 4);
        // Every component face has byte[type] and two double[velocity] arrays.
        for (long count : new long[]{d.uFaces, d.vFaces, d.wFaces}) {
            payload += 17L * count;
            arrays += arrayBytes(count, 1) + 2L * arrayBytes(count, 8);
        }
        long reserve = (arrays + 4L) / 5L; // ceil(20%); no floating-point rounding.
        long required = Math.addExact(Math.addExact(arrays, reserve), FIXED_HEAP_RESERVE);
        return new Estimate(config.nx, config.ny, config.nz, d, payload, arrays, required);
    }

    /** Rejects insufficient configured JVM heap before allocating solver arrays. */
    public static Estimate requireHeap(SimulationConfig config) {
        return requireHeap(config, Runtime.getRuntime().maxMemory());
    }

    /** Explicit budget overload for schedulers and allocation-free checks. */
    public static Estimate requireHeap(SimulationConfig config, long maximumHeapBytes) {
        if (maximumHeapBytes <= 0) throw new IllegalArgumentException("Maximum heap must be positive");
        Estimate estimate = estimate(config);
        if (!estimate.fitsHeap(maximumHeapBytes)) {
            throw new IllegalStateException(estimate.insufficientHeapMessage(maximumHeapBytes));
        }
        return estimate;
    }

    private static long arrayBytes(long length, int elementBytes) {
        long bytes = Math.addExact(ARRAY_HEADER_ALLOWANCE, Math.multiplyExact(length, elementBytes));
        return Math.addExact(bytes, 7L) & ~7L;
    }

    private static Dimensions dimensions(int nx, int ny, int nz) {
        if (nx < 4 || ny < 4 || nz < 4) {
            throw new IllegalArgumentException("Grid dimensions must each be at least 4");
        }
        long cells = product("cell", nx, ny, nz);
        long horizontal = product("horizontal cell", nx, ny, 1L);
        long uFaces = product("u-face", (long) nx + 1L, ny, nz);
        long vFaces = product("v-face", nx, (long) ny + 1L, nz);
        long wFaces = product("w-face", nx, ny, (long) nz + 1L);
        return new Dimensions(horizontal, cells, uFaces, vFaces, wFaces);
    }

    private static long product(String label, long a, long b, long c) {
        final long count;
        try {
            count = Math.multiplyExact(Math.multiplyExact(a, b), c);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("The " + label + " count overflows a 64-bit integer", overflow);
        }
        if (count > MAX_ARRAY_LENGTH) {
            throw new IllegalArgumentException("The " + label + " count " + count
                    + " exceeds the safe Java array length " + MAX_ARRAY_LENGTH);
        }
        return count;
    }

    private static final class Dimensions {
        final long horizontalCells, cells, uFaces, vFaces, wFaces;
        Dimensions(long horizontalCells, long cells, long uFaces, long vFaces, long wFaces) {
            this.horizontalCells = horizontalCells; this.cells = cells;
            this.uFaces = uFaces; this.vFaces = vFaces; this.wFaces = wFaces;
        }
    }

    public static final class Estimate {
        public final int nx, ny, nz;
        public final long horizontalCells, cells, uFaces, vFaces, wFaces;
        public final long arrayPayloadBytes, arrayAllocationBytes, requiredHeapBytes;

        private Estimate(int nx, int ny, int nz, Dimensions d,
                         long payload, long arrays, long required) {
            this.nx = nx; this.ny = ny; this.nz = nz;
            horizontalCells = d.horizontalCells; cells = d.cells;
            uFaces = d.uFaces; vFaces = d.vFaces; wFaces = d.wFaces;
            arrayPayloadBytes = payload; arrayAllocationBytes = arrays; requiredHeapBytes = required;
        }

        public boolean fitsHeap(long maximumHeapBytes) {
            return maximumHeapBytes >= requiredHeapBytes;
        }

        public String insufficientHeapMessage(long maximumHeapBytes) {
            return String.format(Locale.ROOT,
                    "Grid %d x %d x %d needs at least %.3f GiB JVM heap (%d bytes, "
                    + "including 20%% and 256 MiB reserve); this JVM permits %.3f GiB. "
                    + "No solver grid was allocated. Use a host with enough physical RAM and a larger -Xmx. "
                    + "This preflight does not certify physical RAM availability or run time.",
                    nx, ny, nz, requiredHeapBytes / (double) GIB, requiredHeapBytes,
                    maximumHeapBytes / (double) GIB);
        }

        public String toJson(long maximumHeapBytes) {
            return String.format(Locale.ROOT,
                    "{\n  \"grid\": [%d, %d, %d],\n  \"cells\": %d,\n"
                    + "  \"horizontal_cells\": %d,\n  \"u_faces\": %d,\n"
                    + "  \"v_faces\": %d,\n  \"w_faces\": %d,\n"
                    + "  \"array_payload_upper_bound_bytes\": %d,\n"
                    + "  \"array_allocation_upper_bound_bytes\": %d,\n"
                    + "  \"primitive_array_count\": 26,\n"
                    + "  \"array_header_allowance_bytes\": 64,\n"
                    + "  \"heap_reserve_percent\": 20,\n"
                    + "  \"fixed_heap_reserve_bytes\": %d,\n"
                    + "  \"required_heap_bytes\": %d,\n"
                    + "  \"jvm_max_heap_bytes\": %d,\n"
                    + "  \"fits_current_heap\": %s,\n"
                    + "  \"physical_ram_verified\": false,\n"
                    + "  \"grid_allocated\": false,\n"
                    + "  \"assumption\": \"Current double-precision MAC storage, all cells fluid; "
                    + "no simulation or terrain load is performed by this resource CLI\"\n}",
                    nx, ny, nz, cells, horizontalCells, uFaces, vFaces, wFaces,
                    arrayPayloadBytes, arrayAllocationBytes, FIXED_HEAP_RESERVE,
                    requiredHeapBytes, maximumHeapBytes, fitsHeap(maximumHeapBytes));
        }
    }

    /** Usage: GridResources [--preflight] CASE.properties; stdout is JSON. */
    public static void main(String[] args) throws Exception {
        boolean preflight = false;
        Path path = null;
        for (String arg : args) {
            if ("--preflight".equals(arg)) preflight = true;
            else if ("--help".equals(arg)) {
                System.out.println("Usage: GridResources [--preflight] CASE.properties");
                System.out.println("Prints JSON without loading terrain or allocating the solver grid.");
                System.out.println("--preflight exits with code 2 if the configured JVM heap is insufficient.");
                return;
            } else if (arg.startsWith("--") || path != null) {
                throw new IllegalArgumentException("Usage: GridResources [--preflight] CASE.properties");
            } else path = Paths.get(arg);
        }
        if (path == null) throw new IllegalArgumentException("A case.properties path is required");
        SimulationConfig config = SimulationConfig.load(path);
        Estimate estimate = estimate(config);
        long heap = Runtime.getRuntime().maxMemory();
        System.out.println(estimate.toJson(heap));
        if (preflight && !estimate.fitsHeap(heap)) {
            System.err.println(estimate.insufficientHeapMessage(heap));
            System.exit(2);
        }
    }
}
