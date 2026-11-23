package solver;

/** Compatibility entry point. The original GUI calculation is superseded by the reproducible SI-unit solver. */
public final class SRTMSolver {
    private SRTMSolver() {}
    public static void main(String[] args) throws Exception {
        solver.verified.WindSimulation.main(args);
    }
}
