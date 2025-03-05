package solver;

import java.util.logging.Logger;

public class BoundaryConditions {
    private final Grid3D grid;
    private final double windSpeed;
    private final double windDirection;
    private final double[][] terrain;
    private static final Logger logger = Logger.getLogger(BoundaryConditions.class.getName());

    public BoundaryConditions(Grid3D grid, double windSpeed, double windDirection, double[][] terrain) {
        this.grid = grid;
        this.windSpeed = windSpeed;
        this.windDirection = windDirection;
        this.terrain = terrain;
    }

    public void applyBoundaryConditions() {
        logger.info("Applying dynamic boundary conditions...");

        // Разбиваем угол на компоненты скорости (X, Y)
        double vx = windSpeed * Math.sin(Math.toRadians(windDirection)); // X-компонента
        double vy = windSpeed * Math.cos(Math.toRadians(windDirection)); // Y-компонента

        logger.info(String.format("Calculated wind components: Ux = %.3f, Vy = %.3f", vx, vy));

        // ==========================
        // 🔹 **Исправлено определение входных и выходных границ**
        // ==========================
        boolean entersFromLeft = (windDirection > 270 || windDirection < 90);  // Ветер входит с X=0
        boolean entersFromBottom = (windDirection > 0 && windDirection < 180); // Ветер входит с Y=0

        boolean exitsToRight = !entersFromLeft; // Ветер выходит справа
        boolean exitsToTop = !entersFromBottom; // Ветер выходит сверху

        int inletX = entersFromLeft ? 0 : grid.getNX() - 1;
        int inletY = entersFromBottom ? 0 : grid.getNY() - 1;
        int outletX = exitsToRight ? grid.getNX() - 1 : 0;
        int outletY = exitsToTop ? grid.getNY() - 1 : 0;

        logger.info(String.format("Inlet at: X=%d, Y=%d | Outlet at: X=%d, Y=%d", inletX, inletY, outletX, outletY));

        // ==========================
// 🔥 **Выходной поток: переработан алгоритм**
// 🔹 Теперь перед выходом учитываются средние значения передних узлов, чтобы скорость не терялась
// ==========================

// Выход по X (правая граница)
        for (int j = 0; j < grid.getNY(); j++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                int refX = Math.max(1, outletX - 2); // Берем два слоя перед выходом
                double avgUx = (grid.getVelocityU()[refX][j][k] + grid.getVelocityU()[refX + 1][j][k]) / 2;
                double avgVy = (grid.getVelocityV()[refX][j][k] + grid.getVelocityV()[refX + 1][j][k]) / 2;
                double avgWz = (grid.getVelocityW()[refX][j][k] + grid.getVelocityW()[refX + 1][j][k]) / 2;

                    grid.setVelocityU(outletX, j, k, avgUx);
                    grid.setVelocityV(outletX, j, k, avgVy);
                    grid.setVelocityW(outletX, j, k, avgWz);

            }
        }

// Выход по Y (верхняя граница)
        for (int i = 0; i < grid.getNX(); i++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                int refY = Math.max(1, outletY - 2);
                double avgUx = (grid.getVelocityU()[i][refY][k] + grid.getVelocityU()[i][refY + 1][k]) / 2;
                double avgVy = (grid.getVelocityV()[i][refY][k] + grid.getVelocityV()[i][refY + 1][k]) / 2;
                double avgWz = (grid.getVelocityW()[i][refY][k] + grid.getVelocityW()[i][refY + 1][k]) / 2;

                    grid.setVelocityU(i, outletY, k, avgUx);
                    grid.setVelocityV(i, outletY, k, avgVy);
                    grid.setVelocityW(i, outletY, k, avgWz);

            }
        }


        // ==========================
        // **Входной поток ветра (задаём скорость)**
        // ==========================
        for (int j = 0; j < grid.getNY(); j++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                    grid.setVelocityU(inletX, j, k, vx);
                    grid.setVelocityV(inletX, j, k, vy);
                    grid.setVelocityW(inletX, j, k, 0);

            }
        }

        for (int i = 0; i < grid.getNX(); i++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                    grid.setVelocityU(i, inletY, k, vx);
                    grid.setVelocityV(i, inletY, k, vy);
                    grid.setVelocityW(i, inletY, k, 0);

            }
        }



        // ==========================
        // 🔥 **Учет препятствий (terrain)**
        // 🔹 Теперь препятствия полностью блокируют движение ветра
        // ==========================
        for (int i = 0; i < grid.getNX(); i++) {
            for (int j = 0; j < grid.getNY(); j++) {
                int terrainHeight = (int) Math.min(grid.getNZ() - 1, terrain[i][j]);

                for (int k = 0; k <= terrainHeight; k++) {
                    grid.setVelocityU(i, j, k, 0);
                    grid.setVelocityV(i, j, k, 0);
                    grid.setVelocityW(i, j, k, 0);
                }
            }
        }
    }
}
