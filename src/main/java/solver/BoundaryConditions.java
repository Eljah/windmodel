package solver;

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
        int NX = grid.getNX();
        int NY = grid.getNY();
        int NZ = grid.getNZ();

        double windX = windSpeed * Math.cos(Math.toRadians(windDirection));
        double windY = windSpeed * Math.sin(Math.toRadians(windDirection));

        // Учет рельефа с защитой границ
        for (int i = 0; i < NX; i++) {
            for (int j = 0; j < NY; j++) {
                int groundLevel = Math.min((int) terrain[i % terrain.length][j % terrain[0].length], NZ - 1);
                for (int k = 0; k <= groundLevel; k++) {
                    grid.setVelocityU(i, j, k, 0);
                    grid.setVelocityV(i, j, k, 0);
                    grid.setVelocityW(i, j, k, 0);
                }
            }
        }

        // Входной поток с защитой границ
        for (int j = 0; j < NY; j++) {
            for (int k = 0; k < NZ; k++) {
                if (j < NX && k < NZ) {
                    grid.setVelocityU(0, j, k, windX);
                    grid.setVelocityV(0, j, k, windY);
                }
            }
        }

        // Обрабатываем края ящика с защитой от выхода за пределы
        for (int i = 0; i < NX; i++) {
            for (int j = 0; j < NY; j++) {
                for (int k = 0; k < NZ; k++) {
                    if (k <= Math.min(terrain[i % terrain.length][j % terrain[0].length], NZ - 1)) {
                        grid.setVelocityU(i, j, k, 0);
                        grid.setVelocityV(i, j, k, 0);
                        grid.setVelocityW(i, j, k, 0);
                    }
                }
            }
        }
    }
}
