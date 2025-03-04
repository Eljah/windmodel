package solver;

import java.util.logging.Logger;

public class BoundaryConditions {
    private final Grid3D grid;
    private final double windSpeed;
    private final double windDirection;
    private final double[][] terrain;

    public BoundaryConditions(Grid3D grid, double windSpeed, double windDirection, double[][] terrain) {
        this.grid = grid;
        this.windSpeed = windSpeed;
        this.windDirection = windDirection;
        this.terrain = terrain;
    }

    public void applyBoundaryConditions() {
        Logger logger = Logger.getLogger(BoundaryConditions.class.getName());

        // Вектор скорости по направлению ветра
        double ux = windSpeed * Math.cos(Math.toRadians(windDirection));
        double vy = windSpeed * Math.sin(Math.toRadians(windDirection));

        logger.info("Applying boundary conditions...");
        logger.info("Calculated wind components: Ux = " + ux + ", Vy = " + vy);

        // ==========================
        // Входное условие: Dirichlet (задаём скорость)
        // ==========================
        int inletX = 0; // Левая грань
        int inletY = 0; // Нижняя грань

        for (int j = 0; j < grid.getNY(); j++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                grid.setVelocityU(inletX, j, k, ux);
                grid.setVelocityV(inletX, j, k, vy);
                grid.setVelocityW(inletX, j, k, 0);
            }
        }

        for (int i = 0; i < grid.getNX(); i++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                grid.setVelocityU(i, inletY, k, ux);
                grid.setVelocityV(i, inletY, k, vy);
                grid.setVelocityW(i, inletY, k, 0);
            }
        }

        // ==========================
        // Выходное условие: Pressure Outlet (фиксируем давление)
        // ==========================

        int outletX = grid.getNX() - 1; // Правая грань
        int outletY = grid.getNY() - 1; // Верхняя грань

        // Правый выход (X = max)
        for (int j = 0; j < grid.getNY(); j++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                grid.setPressure(outletX, j, k, 0); // Давление = 0 Па
                grid.setVelocityU(outletX, j, k, grid.getVelocityU()[outletX - 1][j][k]);
                grid.setVelocityV(outletX, j, k, grid.getVelocityV()[outletX - 1][j][k]);
                grid.setVelocityW(outletX, j, k, grid.getVelocityW()[outletX - 1][j][k]);
            }
        }

        // Верхний выход (Y = max)
        for (int i = 0; i < grid.getNX(); i++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                grid.setPressure(i, outletY, k, 0); // Давление = 0 Па
                grid.setVelocityU(i, outletY, k, grid.getVelocityU()[i][outletY - 1][k]);
                grid.setVelocityV(i, outletY, k, grid.getVelocityV()[i][outletY - 1][k]);
                grid.setVelocityW(i, outletY, k, grid.getVelocityW()[i][outletY - 1][k]);
            }
        }

        // ==========================
        // Free-slip стенки (нулевое касательное трение)
        // ==========================
        for (int j = 0; j < grid.getNY(); j++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                grid.setVelocityU(grid.getNX() - 1, j, k, grid.getVelocityU()[grid.getNX() - 2][j][k]);
                grid.setVelocityV(grid.getNX() - 1, j, k, grid.getVelocityV()[grid.getNX() - 2][j][k]);
                grid.setVelocityW(grid.getNX() - 1, j, k, grid.getVelocityW()[grid.getNX() - 2][j][k]);
            }
        }

        // ==========================
        // Диагональный выход (X = max, Y = max)
        // ==========================
        for (int k = 0; k < grid.getNZ(); k++) {
            grid.setPressure(outletX, outletY, k, 0); // Фиксируем давление
            grid.setVelocityU(outletX, outletY, k, grid.getVelocityU()[outletX - 1][outletY - 1][k]);
            grid.setVelocityV(outletX, outletY, k, grid.getVelocityV()[outletX - 1][outletY - 1][k]);
            grid.setVelocityW(outletX, outletY, k, grid.getVelocityW()[outletX - 1][outletY - 1][k]);
        }

        // Выходные условия: нулевой градиент скорости (Neumann)
        // Свободный выход ветра (нулевой градиент скорости)
        double[][][] u = grid.getVelocityU();
        double[][][] v = grid.getVelocityV();
        double[][][] w = grid.getVelocityW();

//// Устанавливаем выходные скорости такими же, как входные
//        for (int j = 0; j < grid.getNY(); j++) {
//            for (int k = 0; k < grid.getNZ(); k++) {
//                grid.setVelocityU(grid.getNX() - 1, j, k, u[0][j][k]); // Скорость выхода = скорости входа
//                grid.setVelocityV(grid.getNX() - 1, j, k, v[0][j][k]);
//                grid.setVelocityW(grid.getNX() - 1, j, k, w[0][j][k]);
//            }
//        }
//
//        for (int i = 0; i < grid.getNX(); i++) {
//            for (int k = 0; k < grid.getNZ(); k++) {
//                grid.setVelocityU(i, grid.getNY() - 1, k, u[i][0][k]); // Скорость выхода = скорости входа
//                grid.setVelocityV(i, grid.getNY() - 1, k, v[i][0][k]);
//                grid.setVelocityW(i, grid.getNY() - 1, k, w[i][0][k]);
//            }
//        }

        double[][][] p = grid.getPressure();

// На входе – задаем давление 1 Па
        for (int j = 0; j < grid.getNY(); j++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                grid.setPressure(0, j, k, 1);
            }
        }

// На выходе – давление 0 Па (естественный градиент)
        for (int j = 0; j < grid.getNY(); j++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                grid.setPressure(grid.getNX() - 1, j, k, 0);
            }
        }



        // ==========================
        // Граничные условия на стенках (опционально)
        // ==========================
        for (int i = 0; i < grid.getNX(); i++) {
            for (int j = 0; j < grid.getNY(); j++) {
                grid.setVelocityW(i, j, 0, 0); // Нижняя стенка
                grid.setVelocityW(i, j, grid.getNZ() - 1, 0); // Верхняя стенка
            }
        }

        // **Фиксируем скорость до 0 на всех узлах terrain и ниже**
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


        logger.info("Boundary conditions applied.");
    }
}
