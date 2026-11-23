package solver.verified;

/** Allocation-free regression checks for grid sizing and resource refusal. */
public final class ResourceChecks {
    private static int passed;

    private ResourceChecks() { }

    public static void main(String[] args) {
        legacyGridFitsItsEstablishedHeap();
        requestedGridIsSizedAndRefusedOnEightGiB();
        dimensionsCannotOverflowCellOrFaceArrays();
        externalMaskDimensionsAreChecked();
        constructorRefusesBeforeTouchingTerrain();
        System.out.println("ALL RESOURCE CHECKS PASSED (" + passed + " checks)");
    }

    private static SimulationConfig grid(int nx, int ny, int nz) {
        SimulationConfig c = new SimulationConfig();
        c.nx = nx; c.ny = ny; c.nz = nz;
        return c;
    }

    private static void legacyGridFitsItsEstablishedHeap() {
        SimulationConfig c = grid(48, 48, 72);
        GridResources.Estimate e = GridResources.requireHeap(c, 700L * GridResources.MIB);
        equal(165_888L, e.cells, "legacy cell count");
        equal(24_062_976L, e.arrayPayloadBytes, "hand-counted legacy array payload");
        equal(297_313_024L, e.requiredHeapBytes, "legacy heap including reserve");
        passed++;
    }

    private static void requestedGridIsSizedAndRefusedOnEightGiB() {
        SimulationConfig c = grid(1056, 1056, 72);
        c.validate(); // More than 256 cells per axis is now valid without allocating it.
        GridResources.Estimate e = GridResources.estimate(c);
        equal(80_289_792L, e.cells, "requested cell count");
        equal(11_592_193_536L, e.arrayPayloadBytes, "hand-counted requested array payload");
        equal(14_179_069_696L, e.requiredHeapBytes, "requested heap including reserve");
        expect(IllegalStateException.class, "No solver grid was allocated",
                () -> GridResources.requireHeap(c, 8L * GridResources.GIB));
        GridResources.requireHeap(c, 16L * GridResources.GIB);
        passed++;
    }

    private static void dimensionsCannotOverflowCellOrFaceArrays() {
        expect(IllegalArgumentException.class, "64-bit",
                () -> GridResources.validateDimensions(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
        expect(IllegalArgumentException.class, "Java array",
                () -> GridResources.validateDimensions(50_000, 50_000, 4));
        // Cell count 2,147,483,632 fits the conservative Java limit, but u faces do not.
        expect(IllegalArgumentException.class, "u-face",
                () -> GridResources.validateDimensions(4, 4, 134_217_727));
        expect(IllegalArgumentException.class, "at least 4",
                () -> GridResources.validateDimensions(3, 48, 72));
        passed++;
    }

    private static void externalMaskDimensionsAreChecked() {
        SimulationConfig c = grid(48, 48, 72);
        c.waterMaskFile = "water-mask.bin";
        expect(IllegalArgumentException.class, "water mask", c::validate);
        c.waterMaskNx = 1056; c.waterMaskNy = 1056;
        c.validate();
        c.waterMaskNx = 50_000; c.waterMaskNy = 50_000;
        expect(IllegalArgumentException.class, "water mask", c::validate);
        passed++;
    }

    private static void constructorRefusesBeforeTouchingTerrain() {
        SimulationConfig c = grid(1056, 1056, 72);
        if (GridResources.estimate(c).fitsHeap(Runtime.getRuntime().maxMemory())) {
            System.out.println("Constructor refusal check skipped: this JVM has sufficient heap; no grid allocated.");
            return;
        }
        // Null terrain must never be touched: insufficient heap is detected first.
        expect(IllegalStateException.class, "No solver grid was allocated", () -> new MacSolver(c, null));
        passed++;
    }

    private static void equal(long expected, long actual, String label) {
        if (expected != actual) throw new AssertionError(label + ": expected " + expected + ", got " + actual);
    }

    private static void expect(Class<? extends RuntimeException> type, String message, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            if (!type.isInstance(ex) || ex.getMessage() == null || !ex.getMessage().contains(message)) {
                throw new AssertionError("Expected " + type.getSimpleName() + " containing '" + message + "'", ex);
            }
            return;
        }
        throw new AssertionError("Expected " + type.getSimpleName() + " containing '" + message + "'");
    }
}
