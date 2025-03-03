package solver;

import org.jzy3d.chart.AWTChart;
import org.jzy3d.chart.ChartLauncher;
import org.jzy3d.chart.factories.AWTChartFactory;
import org.jzy3d.colors.Color;
import org.jzy3d.colors.ColorMapper;
import org.jzy3d.colors.colormaps.ColorMapRainbow;
import org.jzy3d.maths.Coord3d;
import org.jzy3d.plot3d.primitives.LineStrip;
import org.jzy3d.plot3d.primitives.Point;
import org.jzy3d.plot3d.rendering.canvas.Quality;

import java.util.logging.Logger;

public class WindVisualizer {
    private static final Logger logger = Logger.getLogger(WindVisualizer.class.getName());

    public static void visualize(double[][][] u, double[][][] v, double[][][] w) {
        AWTChartFactory factory = new AWTChartFactory();
        AWTChart chart = (AWTChart) factory.newChart(Quality.Advanced());

        int NX = u.length;
        int NY = v[0].length;
        int NZ = w[0][0].length;
        int vectorCount = 0;
        double maxVelocity = 0.0;

        // Вычисляем максимальную скорость для нормализации
        for (int i = 0; i < NX; i++)
            for (int j = 0; j < NY; j++)
                for (int k = 0; k < NZ; k++) {
                    double velocity = Math.sqrt(u[i][j][k] * u[i][j][k] +
                            v[i][j][k] * v[i][j][k] +
                            w[i][j][k] * w[i][j][k]);
                    maxVelocity = Math.max(maxVelocity, velocity);
                }

        // Если скорости нулевые, не имеет смысла визуализировать
        if (maxVelocity == 0) {
            logger.warning("All velocities are zero. No wind vectors to display.");
            return;
        }
        logger.warning("Max velocity is "+maxVelocity);

        // Цветовая карта для отображения скорости
        ColorMapper colorMapper = new ColorMapper(new ColorMapRainbow(), 0, maxVelocity);

        double scaleFactor = 1.0 / 48.0; // Максимальная длина вектора = 1/48 размера куба

        // Отрисовываем **все** узлы сетки 24x24x24 (или другого размера)
        for (int i = 0; i < NX; i++) {
            for (int j = 0; j < NY; j++) {
                for (int k = 0; k < NZ; k++) {
                    double ux = u[i][j][k];
                    double vy = v[i][j][k];
                    double wz = w[i][j][k];

                    double velocity = Math.sqrt(ux * ux + vy * vy + wz * wz);
                    if (velocity > 0.0001) { // Фильтр слишком малых значений (артефакты округления)
                        double scale = scaleFactor * velocity / maxVelocity; // Масштабируем длину вектора

                        LineStrip vector = new LineStrip();
                        Coord3d start = new Coord3d(i / (double) NX, j / (double) NY, k / (double) NZ);
                        Coord3d end = new Coord3d(start.x + ux * scale, start.y + vy * scale, start.z + wz * scale);
                        vector.add(new Point(start, Color.BLACK)); // Начало - черное
                        vector.add(new Point(end, colorMapper.getColor(velocity))); // Конец - цвет скорости

                        chart.getScene().getGraph().add(vector);
                        vectorCount++;
                    }
                }
            }
        }

        logger.info("Total vectors drawn: " + vectorCount);
        ChartLauncher.openChart(chart);
    }
}
