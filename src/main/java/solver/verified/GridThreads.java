package solver.verified;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;

/** Bounded CPU parallelism for independent grid ranges; no per-cell tasks. */
public final class GridThreads {
    public static final int THREADS = Math.max(1, Integer.getInteger("wind.threads",
            Math.min(8, Runtime.getRuntime().availableProcessors())));
    private static final ForkJoinPool POOL = THREADS > 1 ? new ForkJoinPool(THREADS) : null;

    private GridThreads() { }

    @FunctionalInterface public interface RangeTask {
        void run(int fromInclusive, int toExclusive);
    }

    /** Each index is assigned exactly once. The caller chooses dependency-free ranges. */
    public static void ranges(int count, int minimumGrain, RangeTask task) {
        if (count <= 0) return;
        int grain = Math.max(minimumGrain, (count + THREADS - 1) / THREADS);
        if (THREADS == 1 || count <= grain) task.run(0, count);
        else POOL.invoke(new Job(0, count, grain, task));
    }

    private static final class Job extends RecursiveAction {
        private final int from, until, grain;
        private final RangeTask task;
        Job(int from, int until, int grain, RangeTask task) {
            this.from=from; this.until=until; this.grain=grain; this.task=task;
        }
        @Override protected void compute() {
            if (until-from <= grain) { task.run(from, until); return; }
            int middle=from+(until-from)/2;
            invokeAll(new Job(from,middle,grain,task),new Job(middle,until,grain,task));
        }
    }
}
