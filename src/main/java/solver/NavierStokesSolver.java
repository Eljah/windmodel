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
    private static final int MAX_ITER = 5000;
    private static final double DT = 0.01, VISCOSITY = 0.001;

    public final Grid3D grid;
    private final BoundaryConditions boundaryConditions;
    private final ExecutorService executor;

    public NavierStokesSolver(double windSpeed, double windDirection, double[][] terrain) {
        this.grid = new Grid3D(NX, NY, NZ);
        this.boundaryConditions = new BoundaryConditions(grid, windSpeed, windDirection, terrain);
        this.executor = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors());

        // Логирование переданных параметров
        Logger logger = Logger.getLogger(NavierStokesSolver.class.getName());
        logger.info("Navier-Stokes Solver initialized.");
        logger.info("Grid Size: " + NX + "x" + NY + "x" + NZ);
        logger.info("Wind Speed: " + windSpeed + " m/s, Wind Direction: " + windDirection + " degrees");
    }

    public void solve() {
        logger.info("Starting Navier-Stokes computation...");
        for (int iter = 0; iter < MAX_ITER; iter++) {
            if (iter % 50 == 0) {
                logger.info("Iteration: " + iter);
                logVelocityStats();
            }
            computeAdvection();
            computeDiffusion();
            solvePressure();
            boundaryConditions.applyBoundaryConditions();
        }
        executor.shutdown();
        logger.info("Computation finished.");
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
                        double advectU = -DT * (u[i][j][k] * (u[i][j][k] - u[i - 1][j][k]) +
                                v[i][j][k] * (u[i][j][k] - u[i][j - 1][k]) +
                                w[i][j][k] * (u[i][j][k] - u[i][j][k - 1]));

                        double advectV = -DT * (u[i][j][k] * (v[i][j][k] - v[i - 1][j][k]) +
                                v[i][j][k] * (v[i][j][k] - v[i][j - 1][k]) +
                                w[i][j][k] * (v[i][j][k] - v[i][j][k - 1]));

                        double advectW = -DT * (u[i][j][k] * (w[i][j][k] - w[i - 1][j][k]) +
                                v[i][j][k] * (w[i][j][k] - w[i][j - 1][k]) +
                                w[i][j][k] * (w[i][j][k] - w[i][j][k - 1]));

                        newU[i][j][k] = u[i][j][k] + advectU;
                        newV[i][j][k] = v[i][j][k] + advectV;
                        newW[i][j][k] = w[i][j][k] + advectW;
                    }
                }
            }

            // Обновление значений в сетке вручную через setVelocity*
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
                    for (int k = 1; k < NZ - 1; k++) {
                        u[i][j][k] += VISCOSITY * DT * (u[i + 1][j][k] - 2 * u[i][j][k] + u[i - 1][j][k]);
                        v[i][j][k] += VISCOSITY * DT * (v[i][j + 1][k] - 2 * v[i][j][k] + v[i][j - 1][k]);
                        w[i][j][k] += VISCOSITY * DT * (w[i][j][k + 1] - 2 * w[i][j][k] + w[i][j][k - 1]);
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
            solver.solve();

            logger.info("Exporting results to VTK...");
            VTKExporter.exportVTK("output.vtk",
                    solver.grid.getVelocityU(),
                    solver.grid.getVelocityV(),
                    solver.grid.getVelocityW(),
                    solver.grid.getPressure(),
                    NX, NY, NZ);
            logger.info("VTK Export completed. Check output.vtk for visualization.");

            // Визуализация тепловой карты скорости
            HeatmapVisualizer.visualizeHeatmap(
                    solver.grid.getVelocityU(),
                    solver.grid.getVelocityV(),
                    solver.grid.getVelocityW()
            );
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Error reading terrain file: " + e.getMessage(), e);
        }
    }
}
