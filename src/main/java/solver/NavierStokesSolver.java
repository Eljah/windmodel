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

    public void solve(double windSpeed) {
        Logger logger = Logger.getLogger(NavierStokesSolver.class.getName());


        // Создаём heatmap для динамического отображения скоростей


        int maxAdditionalIterations = 15000;
        int additionalIterations = 0;
        boolean targetReached = false;

        int iter = 0;
        double inletVelocity = windSpeed;
        double targetVelocityThreshold = windSpeed / 2.0; // Половина входной скорости

        HeatmapVisualizer heatmap = HeatmapVisualizer.createAndShow(
                grid.getVelocityU(), grid.getVelocityV(), grid.getVelocityW(), windSpeed);

        while (true) {
            computeAdvection();
            computeDiffusion();
            solvePressure();
            boundaryConditions.applyBoundaryConditions();

//            if (iter == 1000) {
//                inletVelocity = Math.sqrt(
//                        Math.pow(grid.getVelocityU()[0][0][NZ/2], 2) +
//                                Math.pow(grid.getVelocityV()[0][0][NZ/2], 2) +
//                                Math.pow(grid.getVelocityW()[0][0][NZ/2], 2)
//                );
//                //targetVelocityThreshold = inletVelocity / 2.0; // Половина входной скорости
//                targetVelocityThreshold = inletVelocity / 20; // Половина входной скорости
//                targetReached = false;
//            }

            // Обновляем heatmap каждые 1000 итераций
            if (iter % 1000 == 0) {
                heatmap.updateDataset(grid.getVelocityU(), grid.getVelocityV(), grid.getVelocityW(), iter);
                logger.info("Iteration: " + iter);
            }

            // Проверяем скорость в противоположном углу (верхний правый угол на середине высоты)
            double velocityAtTarget = Math.sqrt(
                    Math.pow(grid.getVelocityU()[NX-1][NY-1][NZ/2], 2) +
                            Math.pow(grid.getVelocityV()[NX-1][NY-1][NZ/2], 2) +
                            Math.pow(grid.getVelocityW()[NX-1][NY-1][NZ/2], 2)
            );

            if (!targetReached && velocityAtTarget >= targetVelocityThreshold) {
                targetReached = true;
                logger.info("Wind reached half of the inlet speed at the farthest corner at iteration: " + iter);
                additionalIterations = maxAdditionalIterations; // Начинаем доп. 15 000 итераций
            }

            logger.info("Velocity at target: " + velocityAtTarget + " threshold: "+targetVelocityThreshold +" inlet: "+inletVelocity);

            // Если целевой угол достиг нужной скорости, отсчитываем доп. 15 000 итераций
            if (targetReached) {
                additionalIterations--;
                if (additionalIterations == 0) break;
            }

            iter++;
        }

        executor.shutdown();
        logger.info("Computation finished after " + iter + " iterations.");

        // Показываем 3D-векторное поле на нижнем и среднем слоях
        //VectorFieldVisualizer.visualizeVectorField(grid.getVelocityU(), grid.getVelocityV(), grid.getVelocityW());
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
                        grid.setVelocityU(i, j, k, newU[i][j][k]);
                        grid.setVelocityV(i, j, k, newV[i][j][k]);
                        grid.setVelocityW(i, j, k, newW[i][j][k]);
                    }
                }
            }
        });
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
            solver.solve(windSpeed);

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
