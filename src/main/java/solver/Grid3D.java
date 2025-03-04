package solver;

public class Grid3D {
    private final int NX, NY, NZ;
    private final double[][][] u, v, w, p;

        public Grid3D(int NX, int NY, int NZ, double[][] terrain) {
            this.NX = NX;
            this.NY = NY;
            this.NZ = NZ;
            this.u = new double[NX][NY][NZ];
            this.v = new double[NX][NY][NZ];
            this.w = new double[NX][NY][NZ];
            this.p = new double[NX][NY][NZ];

            // Начальная инициализация
            for (int i = 0; i < NX; i++) {
                for (int j = 0; j < NY; j++) {
                    int terrainHeight = (int) Math.min(NZ - 1, terrain[i][j]);

                    for (int k = 0; k < NZ; k++) {
                        u[i][j][k] = 0;
                        v[i][j][k] = 0;
                        w[i][j][k] = 0;
                        p[i][j][k] = 0;

                        if (k <= terrainHeight) {
                            u[i][j][k] = 0;
                            v[i][j][k] = 0;
                            w[i][j][k] = 0;
                            p[i][j][k] = 0;
                        }
                    }
                }
            }
        }



    // Методы для получения скоростей
    public double[][][] getVelocityU() {
        return u;
    }

    public double[][][] getVelocityV() {
        return v;
    }

    public double[][][] getVelocityW() {
        return w;
    }

    public double[][][] getPressure() {
        return p;
    }

    // Методы для установки значений скорости и давления с проверкой границ
    public void setVelocityU(int i, int j, int k, double value) {
        if (i >= 0 && i < NX && j >= 0 && j < NY && k >= 0 && k < NZ) {
            u[i][j][k] = value;
        }
    }

    public void setVelocityV(int i, int j, int k, double value) {
        if (i >= 0 && i < NX && j >= 0 && j < NY && k >= 0 && k < NZ) {
            v[i][j][k] = value;
        }
    }

    public void setVelocityW(int i, int j, int k, double value) {
        if (i >= 0 && i < NX && j >= 0 && j < NY && k >= 0 && k < NZ) {
            w[i][j][k] = value;
        }
    }

    public void setPressure(int i, int j, int k, double value) {
        if (i >= 0 && i < NX && j >= 0 && j < NY && k >= 0 && k < NZ) {
            p[i][j][k] = value;
        }
    }

    public int getNX() {
        return NX;
    }

    public int getNY() {
        return NY;
    }

    public int getNZ() {
        return NZ;
    }
}
