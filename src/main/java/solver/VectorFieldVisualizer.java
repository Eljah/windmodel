package solver;

import org.jzy3d.chart.AWTChart;
import org.jzy3d.chart.ChartLauncher;
import org.jzy3d.chart.factories.AWTChartFactory;
import org.jzy3d.colors.Color;
import org.jzy3d.maths.Coord3d;
import org.jzy3d.plot3d.primitives.LineStrip;
import org.jzy3d.plot3d.rendering.canvas.Quality;

public class VectorFieldVisualizer {

    public static void visualizeVectorField(double[][][] u, double[][][] v, double[][][] w) {
        AWTChartFactory factory = new AWTChartFactory();
        AWTChart chart = (AWTChart) factory.newChart(Quality.Advanced());

        int NX = u.length;
        int NY = u[0].length;
        int NZ = u[0][0].length;

        int midZ = NZ / 2;  // Средний слой
        int step = Math.max(1, NX / 24);  // Чтобы не было слишком много векторов
        //int step = Math.max(1, NX );  // Чтобы не было слишком много векторов

        for (int i = 0; i < NX; i += step) {
            for (int j = 0; j < NY; j += step) {
                // Рисуем векторы на нижнем слое (Z = 0)
                addVector(chart, i, j, 0, u[i][j][0], v[i][j][0], w[i][j][0]);

                addVector(chart, i, j, 1, u[i][j][1], v[i][j][1], w[i][j][1]);

                // Рисуем векторы на среднем слое (Z = midZ)
                addVector(chart, i, j, midZ, u[i][j][midZ], v[i][j][midZ], w[i][j][midZ]);
            }
        }

        ChartLauncher.openChart(chart);
    }

    private static void addVector(AWTChart chart, int x, int y, int z, double ux, double vy, double wz) {
        //double scale = 1.0 / 24; // Чтобы векторы не были слишком большими
        //double scale = 1.0; // Чтобы векторы не были слишком большими
        double scale = 1.0 / 4; // Чтобы векторы не были слишком большими


        // Определяем цвет в зависимости от модуля скорости
        double velocityMagnitude = Math.sqrt(ux * ux + vy * vy + wz * wz);
        Color color = getColorByVelocity(velocityMagnitude);

        LineStrip vector = new LineStrip();
        vector.add(new Coord3d(x, y, z));  // Начало вектора
        vector.add(new Coord3d(x + ux * scale, y + vy * scale, z + wz * scale)); // Конец вектора
        vector.setWireframeColor(color);

        chart.getScene().getGraph().add(vector);
    }

    private static Color getColorByVelocity(double velocity) {
        if (velocity < 0.1) return Color.BLUE;
        if (velocity < 0.5) return Color.CYAN;
        if (velocity < 1.0) return Color.GREEN;
        if (velocity < 2.0) return Color.YELLOW;
        return Color.RED;
    }
}
