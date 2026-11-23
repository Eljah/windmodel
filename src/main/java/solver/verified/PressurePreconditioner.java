package solver.verified;

/** Fixed symmetric pressure preconditioner; the fine physical operator is unchanged. */
interface PressurePreconditioner {
    void apply(double[] residual,double[] correction);
    void multiply(double[] input,double[] output);
    long ownedBytes();
    int levelCount();
    int firstHorizontalFactor();
}
