package solver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.logging.Logger;

public class NavierStokesSolver {
    private static final Logger logger = Logger.getLogger(NavierStokesSolver.class.getName());

    //private static final int NX = 24, NY = 24, NZ = 24;
    private static final int NX = 128, NY = 128, NZ = 128;
    private static final int MAX_ITER = 60000;
    //private static final double DT = 0.005, VISCOSITY = 0.0001;

    private static final double DT = 0.005, VISCOSITY = 0.45;

    //private static final double DT = 0.05, VISCOSITY = 0.01;

    public final Grid3D grid;
    private final BoundaryConditions boundaryConditions;
    private final ExecutorService executor;

    double[][] terrain;

    public NavierStokesSolver(double windSpeed, double windDirection, double[][] terrain) {
        this.grid = new Grid3D(NX, NY, NZ, terrain);
        this.boundaryConditions = new BoundaryConditions(grid, windSpeed, windDirection, terrain);
        this.executor = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors());
        this.terrain = terrain;

        // Логирование переданных параметров
        Logger logger = Logger.getLogger(NavierStokesSolver.class.getName());
        logger.info("Navier-Stokes Solver initialized.");
        logger.info("Grid Size: " + NX + "x" + NY + "x" + NZ);
        logger.info("Wind Speed: " + windSpeed + " m/s, Wind Direction: " + windDirection + " degrees");
    }

    public void solve(double windSpeed, double windDirection) {
        Logger logger = Logger.getLogger(NavierStokesSolver.class.getName());

        // ✅ Определение, откуда заходит ветер
        boolean entersFromLeft = (windDirection < 90 || windDirection > 270);  // X=0 если ветер с правой стороны
        boolean entersFromBottom = (windDirection > 0 && windDirection < 180); // Y=0 если ветер снизу

        // ✅ Определение дальнего угла (точки, в которую должен прийти ветер)
        int targetX = entersFromLeft ? NX - 2 : 2;
        int targetY = entersFromBottom ? NY - 2 : 2;

        logger.info(String.format("Target velocity check at X=%d, Y=%d", targetX, targetY));

        int maxAdditionalIterations = 15000; //100; //15000;
        int additionalIterations = 0;
        boolean targetReached = false;

        int iter = 0;
        double targetVelocityThreshold = windSpeed / 2.0;

        HeatmapVisualizer heatmap = HeatmapVisualizer.createAndShow(
                grid.getVelocityU(), grid.getVelocityV(), grid.getVelocityW(), windSpeed);
        //TerrainVisualizer3.visualizeTerrainWithVectors(NX, NY, NZ, terrain, grid.getVelocityU(), grid.getVelocityV(), grid.getVelocityW());


        while (true) {
            computeAdvection();
            computeDiffusion();
            solvePressure();
            boundaryConditions.applyBoundaryConditions();

            if (iter % 1000 == 0) {
                heatmap.updateDataset(grid.getVelocityU(), grid.getVelocityV(), grid.getVelocityW(), iter);
                //TerrainVisualizer3.updateVectors(terrain, grid.getVelocityU(), grid.getVelocityV(), grid.getVelocityW(), NX, NY, NZ, iter);

                logger.info("Iteration: " + iter);
            }

            if (iter % 10000 == 0) {
                //TerrainVisualizer3.updateVectors(terrain, grid.getVelocityU(), grid.getVelocityV(), grid.getVelocityW(), NX, NY, NZ, iter);
                TerrainVisualizer3.visualizeTerrainWithVectors(NX, NY, NZ, terrain, grid.getVelocityU(), grid.getVelocityV(), grid.getVelocityW());
            }

            // ✅ Проверяем скорость в **дальнем вуглу**
            double velocityAtTarget = Math.sqrt(
                    Math.pow(grid.getVelocityU()[targetX][targetY][NZ / 2 ], 2) +
                            Math.pow(grid.getVelocityV()[targetX][targetY][NZ / 2 ], 2) +
                            Math.pow(grid.getVelocityW()[targetX][targetY][NZ / 2], 2)
            );

            logger.info(String.format("Target speed: %.3f, threshold speed: %.3f, inlet speed: %.3f, targetX=%d, targetY=%d",
                    velocityAtTarget, targetVelocityThreshold, windSpeed, targetX, targetY));

            if (!targetReached && velocityAtTarget >= targetVelocityThreshold) {
                targetReached = true;
                logger.info("Wind reached half of the inlet speed at the farthest corner at iteration: " + iter);
                additionalIterations = maxAdditionalIterations;
            }

            if (targetReached) {
                additionalIterations--;
                if (additionalIterations == 0) break;
            }

            iter++;
        }

        executor.shutdown();
        logger.info("Computation finished after " + iter + " iterations.");
    }






    private void computeAdvection() {
        executor.submit(() -> {
            double[][][] u = grid.getVelocityU();
            double[][][] v = grid.getVelocityV();
            double[][][] w = grid.getVelocityW();

            double[][][] newU = new double[NX][NY][NZ];
            double[][][] newV = new double[NX][NY][NZ];
            double[][][] newW = new double[NX][NY][NZ];

            for (int i = 1; i < NX - 1; i++) {
                for (int j = 1; j < NY - 1; j++) {
                    for (int k = 1; k < NZ - 1; k++) {
                        // Lax-Wendroff: аппроксимация второго порядка
                        double dUdx = (u[i + 1][j][k] - u[i - 1][j][k]) / 2.0;
                        double dVdy = (v[i][j + 1][k] - v[i][j - 1][k]) / 2.0;
                        double dWdz = (w[i][j][k + 1] - w[i][j][k - 1]) / 2.0;

                        double d2Udx2 = (u[i + 1][j][k] - 2 * u[i][j][k] + u[i - 1][j][k]);
                        double d2Vdy2 = (v[i][j + 1][k] - 2 * v[i][j][k] + v[i][j - 1][k]);
                        double d2Wdz2 = (w[i][j][k + 1] - 2 * w[i][j][k] + w[i][j][k - 1]);

                        newU[i][j][k] = u[i][j][k] - DT * (u[i][j][k] * dUdx + v[i][j][k] * dVdy + w[i][j][k] * dWdz)
                                + VISCOSITY * d2Udx2;
                        newV[i][j][k] = v[i][j][k] - DT * (u[i][j][k] * dUdx + v[i][j][k] * dVdy + w[i][j][k] * dWdz)
                                + VISCOSITY * d2Vdy2;
                        newW[i][j][k] = w[i][j][k] - DT * (u[i][j][k] * dUdx + v[i][j][k] * dVdy + w[i][j][k] * dWdz)
                                + VISCOSITY * d2Wdz2;
                    }
                }
            }

            // Обновляем сетку
            for (int i = 1; i < NX - 1; i++) {
                for (int j = 1; j < NY - 1; j++) {
                    for (int k = 1; k < NZ - 1; k++) {
                        grid.setVelocityU(i, j, k, safeValue(newU[i][j][k]));
                        grid.setVelocityV(i, j, k, safeValue(newV[i][j][k]));
                        grid.setVelocityW(i, j, k, safeValue(newW[i][j][k]));
                    }
                }
            }
        });
    }

    double safeValue(double val) {
        if (Double.isNaN(val) || Double.isInfinite(val)) return 0.0;
        //return Math.max(-1e6, Math.min(1e6, val)); // Ограничение значений
        return Math.max(0, Math.min(200, val)); // Ограничение значений
    }



    private void computeDiffusion() {
        executor.submit(() -> {
            double[][][] u = grid.getVelocityU();
            double[][][] v = grid.getVelocityV();
            double[][][] w = grid.getVelocityW();

            for (int i = 1; i < NX - 1; i++) {
                for (int j = 1; j < NY - 1; j++) {
                    int terrainHeight = (int) Math.min(NZ - 1, terrain[i][j]);

                    for (int k = 1; k < NZ - 1; k++) {
                        if (k <= terrainHeight) continue; // **Пропускаем узлы под terrain**

                        u[i][j][k] += VISCOSITY * DT * (u[i+1][j][k] - 2*u[i][j][k] + u[i-1][j][k]);
                        v[i][j][k] += VISCOSITY * DT * (v[i][j+1][k] - 2*v[i][j][k] + v[i][j-1][k]);
                        w[i][j][k] += VISCOSITY * DT * (w[i][j][k+1] - 2*w[i][j][k] + w[i][j][k-1]);
                    }
                }
            }
        });
    }


    private void solvePressure() {
        executor.submit(() -> {
            double[][][] p = grid.getPressure();

            for (int i = 1; i < NX - 1; i++)
                for (int j = 1; j < NY - 1; j++)
                    for (int k = 1; k < NZ - 1; k++) {
                        p[i][j][k] = (p[i+1][j][k] + p[i-1][j][k] +
                                p[i][j+1][k] + p[i][j-1][k] +
                                p[i][j][k+1] + p[i][j][k-1]) / 6.0;
                    }
        });
    }

    private void logVelocityStats() {
        double maxU = Double.NEGATIVE_INFINITY;
        double maxV = Double.NEGATIVE_INFINITY;
        double maxW = Double.NEGATIVE_INFINITY;
        double sumU = 0, sumV = 0, sumW = 0;
        int count = 0;

        double[][][] u = grid.getVelocityU();
        double[][][] v = grid.getVelocityV();
        double[][][] w = grid.getVelocityW();

        for (int i = 0; i < NX; i++)
            for (int j = 0; j < NY; j++)
                for (int k = 0; k < NZ; k++) {
                    maxU = Math.max(maxU, Math.abs(u[i][j][k]));
                    maxV = Math.max(maxV, Math.abs(v[i][j][k]));
                    maxW = Math.max(maxW, Math.abs(w[i][j][k]));
                    sumU += Math.abs(u[i][j][k]);
                    sumV += Math.abs(v[i][j][k]);
                    sumW += Math.abs(w[i][j][k]);
                    count++;
                }

        logger.info(String.format("Velocity Stats: Max U=%.5f, Max V=%.5f, Max W=%.5f, Avg U=%.5f, Avg V=%.5f, Avg W=%.5f",
                maxU, maxV, maxW, sumU / count, sumV / count, sumW / count));
    }

    public static double[][] loadTerrain(String filename) throws IOException {
        return Files.lines(Paths.get(filename))
                .map(line -> Arrays.stream(line.split("\\s+")).mapToDouble(Double::parseDouble).toArray())
                .toArray(double[][]::new);
    }

    public static void main(String[] args) {
        if (args.length < 3) {
            System.out.println("Usage: java NavierStokesSolver <windSpeed> <windDirection> <terrainFile>");
            return;
        }

        double windSpeed = Double.parseDouble(args[0]);
        double windDirection = Double.parseDouble(args[1]);
        String terrainFile = args[2];

        try {
            double[][] terrain = loadTerrain(terrainFile);
            NavierStokesSolver solver = new NavierStokesSolver(windSpeed, windDirection, terrain);
            TerrainVisualizer.visualizeTerrain(NX, NY, NZ, terrain);
            solver.solve(windSpeed, windDirection);

            logger.info("Exporting results to VTK...");
            VTKExporter.exportVTK("output.vtk",
                    solver.grid.getVelocityU(),
                    solver.grid.getVelocityV(),
                    solver.grid.getVelocityW(),
                    solver.grid.getPressure(),
                    NX, NY, NZ);
            logger.info("VTK Export completed. Check output.vtk for visualization.");

//            // Визуализация тепловой карты скорости
//            HeatmapVisualizer.visualizeHeatmap(
//                    solver.grid.getVelocityU(),
//                    solver.grid.getVelocityV(),
//                    solver.grid.getVelocityW()
//            );
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Error reading terrain file: " + e.getMessage(), e);
        }
    }
}
