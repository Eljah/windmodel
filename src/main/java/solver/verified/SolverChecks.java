package solver.verified;

import java.util.Locale;
import java.util.Random;

/**
 * Dependency-free numerical checks. Run with Java assertions either enabled or disabled:
 * checks throw explicitly, and no JUnit, network or GUI is required.
 * The synthetic domains below are verification fixtures, never Uslon input data.
 */
public final class SolverChecks {
    private static int passed;

    private SolverChecks() {}

    public static void main(String[] args) {
        Locale.setDefault(Locale.ROOT);
        projectionAndOperatorIdentity();
        uniformFlowAllQuadrants();
        mixedBoundaryPoissonConvergence();
        transverseVelocityTransport();
        System.out.printf(Locale.ROOT, "ALL CHECKS PASSED (%d numerical checks)%n", passed);
    }

    private static SimulationConfig fixture(int nx, int ny, int nz) {
        SimulationConfig c = new SimulationConfig();
        c.nx = nx; c.ny = ny; c.nz = nz;
        c.lengthX = 24; c.lengthY = 18; c.zMin = 0; c.zMax = 12;
        c.speed = 3; c.windFromDegrees = 135;
        c.viscosity = 0.2; c.freeSlipBottom = true;
        c.sliceAgl = 0.1;
        c.pressureTolerance = 1e-11;
        c.pressureMaxIterations = 4000;
        return c;
    }

    private static Terrain flat(SimulationConfig c) {
        return Terrain.flat(-c.lengthX / 2, c.lengthX / 2,
                -c.lengthY / 2, c.lengthY / 2, -100);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static double rmsDivergence(MacSolver s) {
        double sum = 0;
        for (int id : s.active) {
            int k = id / s.nxy, j = (id % s.nxy) / s.nx, i = id % s.nx;
            double d = s.divergence(i, j, k);
            sum += d * d;
        }
        return Math.sqrt(sum / s.active.length);
    }

    private static void projectionAndOperatorIdentity() {
        SimulationConfig c = fixture(14, 12, 10);
        MacSolver s = new MacSolver(c, flat(c));
        Random random = new Random(2718281828L);
        int negatives = 0;
        for (MacSolver.Face f : new MacSolver.Face[]{s.u, s.v, s.w}) {
            for (int id = 0; id < f.values.length; id++) {
                if (f.type[id] == 1) {
                    f.values[id] = 6 * (random.nextDouble() - 0.5);
                    if (f.values[id] < 0) negatives++;
                }
            }
        }
        require(negatives > 100, "Projection fixture must contain signed velocities");
        s.applyBoundaries();
        double dt = 0.075;
        double before = rmsDivergence(s);
        double[] expectedRhs = new double[s.n];
        for (int id : s.active) {
            int k = id / s.nxy, j = (id % s.nxy) / s.nx, i = id % s.nx;
            expectedRhs[id] = -s.divergence(i, j, k) / dt;
        }
        s.project(dt);
        double after = rmsDivergence(s);
        double[] ap = new double[s.n];
        s.applyPressureOperator(s.pressure, ap);
        double identityMax = 0, rhsMax = 0;
        for (int id : s.active) {
            int k = id / s.nxy, j = (id % s.nxy) / s.nx, i = id % s.nx;
            double residual = expectedRhs[id] - ap[id];
            identityMax = Math.max(identityMax,
                    Math.abs(s.divergence(i, j, k) + dt * residual));
            rhsMax = Math.max(rhsMax, Math.abs(s.rhs[id] - expectedRhs[id]));
        }
        require(before > 0.1, "Projection fixture has no substantial divergence");
        require(after / before < 2e-10, "Projection did not sufficiently reduce divergence: " + after / before);
        require(identityMax < 5e-13, "D u = -dt (b-Ap) mismatch: " + identityMax);
        require(rhsMax == 0, "Projection assembled an unexpected right-hand side");
        double[] diagnostics = s.diagnostics();
        require(diagnostics[4] < 1e-9, "Projected global flux does not balance: " + diagnostics[4]);
        for (MacSolver.Face f : new MacSolver.Face[]{s.u, s.v, s.w}) {
            for (int id = 0; id < f.values.length; id++) {
                if (f.type[id] == 0) require(f.values[id] == 0, "Projection changed a blocked face");
                if (f.type[id] == 2) require(f.values[id] == (f.component == 0 ? s.uIn : s.vIn),
                        "Projection changed a prescribed inlet face");
            }
        }
        passed++;
        System.out.printf(Locale.ROOT,
                "PASS random_projection: rms_before=%.12g rms_after=%.12g reduction=%.12g identity_max=%.12g relative_flux=%.12g cg_iterations=%d%n",
                before, after, after / before, identityMax, diagnostics[4], s.lastPressureIterations);
    }

    private static void uniformFlowAllQuadrants() {
        for (double from : new double[]{135, 225, 315, 45}) {
            SimulationConfig c = fixture(12, 10, 8);
            c.windFromDegrees = from;
            MacSolver s = new MacSolver(c, flat(c));
            s.initialize();
            for (int step = 0; step < 10; step++) s.advance(Math.min(0.025, s.stableDt()));
            double maxError = 0;
            for (MacSolver.Face f : new MacSolver.Face[]{s.u, s.v, s.w}) {
                double component = f.component == 0 ? c.east() : f.component == 1 ? c.north() : 0;
                for (int id = 0; id < f.values.length; id++) {
                    double expected = f.type[id] == 0 ? 0 : component;
                    maxError = Math.max(maxError, Math.abs(f.values[id] - expected));
                }
            }
            double[] diagnostics = s.diagnostics();
            require(maxError < 1e-11, "Uniform flow changed for from=" + from + ": " + maxError);
            require(diagnostics[0] < 1e-12, "Uniform flow is not divergence-free for from=" + from);
            require(diagnostics[4] < 1e-12, "Uniform flow flux mismatch for from=" + from);
            passed++;
            System.out.printf(Locale.ROOT,
                    "PASS uniform_flow: from_deg=%.0f east=%.12g north=%.12g steps=%d max_error=%.12g rms_divergence=%.12g relative_flux=%.12g%n",
                    from, c.east(), c.north(), s.step, maxError, diagnostics[0], diagnostics[4]);
        }
    }

    private static double poissonError(int nx) {
        SimulationConfig c = fixture(nx, 5, 6);
        c.lengthX = 2; c.lengthY = 3; c.zMax = 4;
        c.windFromDegrees = 270;
        c.pressureTolerance = 1e-12;
        MacSolver s = new MacSolver(c, flat(c));
        double wave = Math.PI / (2 * c.lengthX);
        double[] exact = new double[s.n], b = new double[s.n], numerical = new double[s.n];
        for (int id : s.active) {
            int i = id % s.nx;
            exact[id] = Math.cos(wave * (s.x(i) + c.lengthX / 2));
            b[id] = wave * wave * exact[id];
        }
        s.solvePressure(b, numerical);
        double error2 = 0, exact2 = 0;
        for (int id : s.active) {
            double error = numerical[id] - exact[id];
            error2 += error * error;
            exact2 += exact[id] * exact[id];
        }
        double relativeL2 = Math.sqrt(error2 / exact2);
        double lambdaDiscrete = 4 * Math.pow(Math.sin(wave * s.dx / 2), 2) / (s.dx * s.dx);
        double predicted = wave * wave / lambdaDiscrete - 1;
        require(Math.abs(relativeL2 - predicted) < 1e-9,
                "Mixed-boundary Poisson does not match its discrete cosine eigenmode: nx=" + nx);
        System.out.printf(Locale.ROOT,
                "INFO mixed_boundary_poisson: nx=%d relative_l2_error=%.12g discrete_eigenmode_error=%.12g pressure_residual=%.12g%n",
                nx, relativeL2, predicted, s.lastPressureResidual);
        return relativeL2;
    }

    private static void mixedBoundaryPoissonConvergence() {
        double coarse = poissonError(16), fine = poissonError(32);
        double ratio = coarse / fine;
        require(ratio > 3.9 && ratio < 4.1, "Expected second-order Poisson convergence, got ratio=" + ratio);
        passed++;
        System.out.printf(Locale.ROOT,
                "PASS poisson_second_order: nx_coarse=16 nx_fine=32 error_ratio=%.12g order=%.12g%n",
                ratio, Math.log(ratio) / Math.log(2));
    }

    private static void transverseVelocityTransport() {
        // A broad domain puts the impermeable y boundaries far from the centreline.
        // Compare only the central x half. This isolates u*d(v)/dx without adding
        // periodic production boundary modes. The exact infinite-span solution is
        // u=1, v=0.5*sin(2*pi*(x+0.5-t)), w=0, with nu=0.
        SimulationConfig c = fixture(128, 6, 4);
        c.lengthX = 1; c.lengthY = 1e6; c.zMax = 1;
        c.windFromDegrees = 270; c.speed = 1; c.viscosity = 0;
        c.pressureTolerance = 1e-11;
        MacSolver s = new MacSolver(c, flat(c));
        double amplitude = 0.5, wave = 2 * Math.PI;
        for (int k = 0; k < s.v.sz; k++) for (int j = 0; j < s.v.sy; j++) for (int i = 0; i < s.v.sx; i++) {
            int id = s.v.index(i, j, k);
            if (s.v.type[id] == 1) s.v.values[id] = amplitude * Math.sin(wave * (s.x(i) + 0.5));
        }
        s.initialize();
        for (int step = 0; step < 5; step++) s.advance(0.002);
        double error2 = 0, unchangedError2 = 0;
        int count = 0, j = c.ny / 2, k = c.nz / 2;
        for (int i = c.nx / 4; i < 3 * c.nx / 4; i++) {
            double exact = amplitude * Math.sin(wave * (s.x(i) + 0.5 - s.time));
            double initial = amplitude * Math.sin(wave * (s.x(i) + 0.5));
            double error = s.v.values[s.v.index(i, j, k)] - exact;
            error2 += error * error;
            unchangedError2 += (initial - exact) * (initial - exact);
            count++;
        }
        double error = Math.sqrt(error2 / count), unchangedError = Math.sqrt(unchangedError2 / count);
        require(error < 0.001, "Cross-component advection differs from analytic transport: " + error);
        require(error < 0.05 * unchangedError, "Transverse field did not advect in the expected direction");
        passed++;
        System.out.printf(Locale.ROOT,
                "PASS transverse_transport: time=%.12g rms_error=%.12g stationary_field_error=%.12g rms_divergence=%.12g%n",
                s.time, error, unchangedError, rmsDivergence(s));
    }
}
