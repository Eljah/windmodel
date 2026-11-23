package solver.verified;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Random;
import java.util.Set;

/** Allocation-free large-grid checks plus a small fixture for pressure-workspace reuse. */
public final class ResourceChecks {
    private static int passed;

    private ResourceChecks() { }

    public static void main(String[] args) throws Exception {
        legacyGridFitsItsEstablishedHeap();
        requestedGridFitsEightGiBOnlyInCompactMode();
        multigridStorageIsIncludedBeforeReserves();
        dimensionsCannotOverflowCellOrFaceArrays();
        externalMaskDimensionsAreChecked();
        constructorRefusesBeforeTouchingTerrain();
        compactWorkspacePreservesTheNumericalState();
        System.out.println("ALL RESOURCE CHECKS PASSED (" + passed + " checks)");
    }

    private static SimulationConfig grid(int nx, int ny, int nz) {
        SimulationConfig c = new SimulationConfig();
        c.nx = nx; c.ny = ny; c.nz = nz;
        return c;
    }

    private static void legacyGridFitsItsEstablishedHeap() {
        SimulationConfig c = grid(48, 48, 72);
        GridResources.Estimate e = GridResources.requireHeap(c, 700L * GridResources.MIB, false, false, 4);
        equal(165_888L, e.cells, "legacy cell count");
        equal(17_595_392L, e.arrayPayloadBytes, "hand-counted legacy array payload");
        equal(289_551_463L, e.requiredHeapBytes, "legacy heap including reserve");
        passed++;
    }

    private static void requestedGridFitsEightGiBOnlyInCompactMode() {
        SimulationConfig c = grid(1056, 1056, 72);
        c.validate(); // More than 256 cells per axis is now valid without allocating it.
        GridResources.Estimate e = GridResources.estimate(c, false, false, 4);
        equal(80_289_792L, e.cells, "requested cell count");
        equal(8_460_893_696L, e.arrayPayloadBytes, "hand-counted requested standard array payload");
        equal(10_421_509_428L, e.requiredHeapBytes, "requested standard heap including reserve");
        expect(IllegalStateException.class, "No solver grid was allocated",
                () -> GridResources.requireHeap(c, 8L * GridResources.GIB, false, false, 4));
        GridResources.requireHeap(c, 16L * GridResources.GIB, false, false, 4);
        GridResources.Estimate compact = GridResources.requireHeap(c, 8L * GridResources.GIB, true, false, 4);
        equal(6_533_938_688L, compact.arrayPayloadBytes, "requested compact array payload");
        equal(8_109_163_188L, compact.requiredHeapBytes, "requested compact heap including reserve");
        expect(IllegalStateException.class, "No solver grid was allocated",
                () -> GridResources.requireHeap(c, 7L * GridResources.GIB, true, false, 4));
        passed++;
    }

    private static void compactWorkspacePreservesTheNumericalState() throws Exception {
        String previous = System.getProperty("wind.compact");
        String previousMultigrid = System.getProperty("wind.mg");
        try {
            System.setProperty("wind.mg", "false");
            SimulationConfig c = grid(12, 10, 8);
            c.lengthX = 24; c.lengthY = 20; c.zMin = 0; c.zMax = 16;
            c.speed = 3; c.windFromDegrees = 135; c.sliceAgl = 0.1;
            c.pressureTolerance = 1e-11; c.pressureMaxIterations = 4000;
            Terrain terrain = Terrain.flat(-12, 12, -10, 10, 1.1);
            System.setProperty("wind.compact", "false");
            MacSolver standard = new MacSolver(c, terrain);
            System.setProperty("wind.compact", "true");
            MacSolver compact = new MacSolver(c, terrain);
            checkAllocatedPayload(standard);
            checkAllocatedPayload(compact);
            MacSolver.Face[] expected = {standard.u, standard.v, standard.w};
            MacSolver.Face[] actual = {compact.u, compact.v, compact.w};
            Random random = new Random(782341);
            for (int f = 0; f < expected.length; f++) {
                for (int id = 0; id < expected[f].values.length; id++) {
                    if (expected[f].type[id] == 1) {
                        double value = expected[f].values[id] + 0.4 * (random.nextDouble() - 0.5);
                        expected[f].values[id] = value;
                        actual[f].values[id] = value;
                    }
                }
            }
            standard.initialize(); compact.initialize();
            for (int step = 0; step < 4; step++) {
                standard.advance(0.02); compact.advance(0.02);
                sameBits(standard.pressure, compact.pressure, "pressure");
                sameBits(standard.rhs, compact.rhs, "projection rhs");
                for (int f = 0; f < expected.length; f++) sameBits(expected[f].values, actual[f].values, "velocity " + f);
                equal(standard.lastPressureIterations, compact.lastPressureIterations, "pressure iteration count");
                equal(Double.doubleToLongBits(standard.lastPressureResidual),
                        Double.doubleToLongBits(compact.lastPressureResidual), "true pressure residual");
                if (!Double.isNaN(compact.lastChange) || !Double.isFinite(standard.lastChange))
                    throw new AssertionError("Only compact whole-volume lastChange must be disabled");
                if (compact.residual != compact.u.buffer || compact.direction != compact.v.buffer
                        || compact.preconditioned != compact.w.buffer || compact.product != compact.preconditioned)
                    throw new AssertionError("Pressure scratch did not follow swapped face buffers");
            }
            passed++;
            System.out.println("PASS compact_workspace: four swaps; velocities, pressure, RHS and residuals bitwise equal");
            multigridKeepsAliasedInputAndSolverState(compact);
        } finally {
            if (previous == null) System.clearProperty("wind.compact");
            else System.setProperty("wind.compact", previous);
            if (previousMultigrid == null) System.clearProperty("wind.mg");
            else System.setProperty("wind.mg", previousMultigrid);
        }
    }

    private static void multigridStorageIsIncludedBeforeReserves() {
        SimulationConfig c = grid(1056, 1056, 72);
        GridResources.Estimate factor4 = GridResources.requireHeap(c, 8L * GridResources.GIB, true, true, 4);
        equal(160_643_232L, factor4.multigridAdditionalAllocationBytes, "MG4 coarse allocation bound");
        equal(6_694_583_008L, factor4.totalAllocationBytes, "MG4 total allocation bound");
        equal(8_301_935_066L, factor4.requiredHeapBytes, "MG4 heap including reserve");
        GridResources.Estimate factor2 = GridResources.estimate(c, true, true, 2);
        equal(642_565_064L, factor2.multigridAdditionalAllocationBytes, "MG2 coarse allocation bound");
        equal(8_880_241_264L, factor2.requiredHeapBytes, "MG2 heap including reserve");
        expect(IllegalStateException.class, "No solver grid was allocated",
                () -> GridResources.requireHeap(c, 8L * GridResources.GIB, true, true, 2));
        GridResources.requireHeap(c, 8704L * GridResources.MIB, true, true, 2);
        expect(IllegalArgumentException.class, "factor", () -> GridResources.estimate(c, true, true, 3));
        passed++;
    }

    private static void multigridKeepsAliasedInputAndSolverState(MacSolver s) {
        for (int id : s.active) s.residual[id] = Math.sin(id * 0.731);
        double[][] borrowed = {s.residual, s.direction, s.pressure, s.rhs,
                s.u.values, s.v.values, s.w.values, s.inverseLineDiagonal};
        double[][] before = new double[borrowed.length][];
        for (int i = 0; i < borrowed.length; i++) before[i] = borrowed[i].clone();
        boolean[] fluid = s.fluid.clone(); byte[] connectivity = s.connectivity.clone();
        PressureMultigrid mg = new PressureMultigrid(s.nx, s.ny, s.nz, s.fluid,
                s.connectivity, s.inverseLineDiagonal, s.cx, s.cy, s.cz, 4);
        mg.apply(s.residual, s.preconditioned);
        double[] correction = Arrays.copyOf(s.preconditioned, s.n);
        for (int i = 0; i < borrowed.length; i++) sameBits(before[i], borrowed[i], "MG borrowed array " + i);
        if (!Arrays.equals(fluid, s.fluid) || !Arrays.equals(connectivity, s.connectivity))
            throw new AssertionError("MG changed borrowed fluid topology");
        Arrays.fill(s.preconditioned, Double.NaN);
        mg.apply(s.residual, s.preconditioned);
        for (int id = 0; id < s.n; id++) {
            if (!Double.isFinite(s.preconditioned[id])
                    || Double.doubleToLongBits(correction[id]) != Double.doubleToLongBits(s.preconditioned[id]))
                throw new AssertionError("MG depends on dirty aliased output at " + id);
        }
        for (int i = 0; i < borrowed.length; i++) sameBits(before[i], borrowed[i], "MG repeated borrowed array " + i);
        expect(IllegalArgumentException.class, "Distinct", () -> mg.apply(s.residual, s.residual));
        passed++;
        System.out.println("PASS multigrid_aliases: residual/direction/velocities/pressure/topology unchanged; dirty output safe");
    }

    /** Count actual distinct primitive arrays, so an accidental lost alias fails the budget check. */
    private static void checkAllocatedPayload(MacSolver solver) throws IllegalAccessException {
        Set<Object> arrays = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Object owner : new Object[]{solver, solver.u, solver.v, solver.w}) {
            for (Field field : owner.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || !field.getType().isArray()
                        || !field.getType().getComponentType().isPrimitive()) continue;
                field.setAccessible(true);
                arrays.add(field.get(owner));
            }
        }
        long payload = 0;
        for (Object array : arrays) {
            Class<?> component = array.getClass().getComponentType();
            int width = component == double.class ? 8 : component == int.class ? 4 : 1;
            payload += (long) Array.getLength(array) * width;
        }
        GridResources.Estimate estimate = GridResources.estimate(solver.config, solver.compactMemory, false, 4);
        equal(estimate.primitiveArrayCount, arrays.size(), "distinct primitive array count");
        equal(estimate.arrayPayloadBytes - 4L * (solver.n - solver.active.length), payload,
                "actual primitive payload including shared buffers");
    }

    private static void sameBits(double[] expected, double[] actual, String label) {
        equal(expected.length, actual.length, label + " length");
        for (int id = 0; id < expected.length; id++) {
            if (Double.doubleToLongBits(expected[id]) != Double.doubleToLongBits(actual[id]))
                throw new AssertionError(label + " differs at " + id);
        }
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
