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

        // Входное условие: ветер входит через X=0 и Y=0
        int inletX = 0; // Левая грань
        int inletY = 0; // Нижняя грань

        for (int j = 0; j < grid.getNY(); j++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                grid.setVelocityU(inletX, j, k, ux); // Ветер входит слева
                grid.setVelocityV(inletX, j, k, vy);
                grid.setVelocityW(inletX, j, k, 0);
            }
        }

        for (int i = 0; i < grid.getNX(); i++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                grid.setVelocityU(i, inletY, k, ux);
                grid.setVelocityV(i, inletY, k, vy); // Ветер входит снизу
                grid.setVelocityW(i, inletY, k, 0);
            }
        }

        // Выходное условие: ветер выходит через X=max и Y=max
        int outletX = grid.getNX() - 1; // Правая грань
        int outletY = grid.getNY() - 1; // Верхняя грань

        for (int j = 0; j < grid.getNY(); j++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                grid.setVelocityU(outletX, j, k, grid.getVelocityU()[outletX - 1][j][k]);
                grid.setVelocityV(outletX, j, k, grid.getVelocityV()[outletX - 1][j][k]);
                grid.setVelocityW(outletX, j, k, grid.getVelocityW()[outletX - 1][j][k]);
            }
        }

        for (int i = 0; i < grid.getNX(); i++) {
            for (int k = 0; k < grid.getNZ(); k++) {
                grid.setVelocityU(i, outletY, k, grid.getVelocityU()[i][outletY - 1][k]);
                grid.setVelocityV(i, outletY, k, grid.getVelocityV()[i][outletY - 1][k]);
                grid.setVelocityW(i, outletY, k, grid.getVelocityW()[i][outletY - 1][k]);
            }
        }

        logger.info("Boundary conditions applied.");
    }

}
