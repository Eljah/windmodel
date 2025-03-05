package solver;

import org.jzy3d.chart.AWTChart;
import org.jzy3d.chart.ChartLauncher;
import org.jzy3d.chart.factories.AWTChartFactory;
import org.jzy3d.colors.Color;
import org.jzy3d.colors.ColorMapper;
import org.jzy3d.colors.colormaps.ColorMapRainbow;
import org.jzy3d.maths.Coord3d;
import org.jzy3d.maths.Range;
import org.jzy3d.plot3d.builder.Mapper;
import org.jzy3d.plot3d.builder.SurfaceBuilder;
import org.jzy3d.plot3d.builder.concrete.OrthonormalGrid;
import org.jzy3d.plot3d.primitives.LineStrip;
import org.jzy3d.plot3d.primitives.Shape;
import org.jzy3d.plot3d.rendering.canvas.Quality;

import java.util.ArrayList;
import java.util.List;

public class TerrainVisualizer2 {

    public static void visualizeTerrainSurface(int NX, int NY, int NZ, double[][] terrain) {
        AWTChartFactory factory = new AWTChartFactory();
        AWTChart chart = (AWTChart) factory.newChart(Quality.Advanced());

        // Определяем функцию рельефа
        Mapper mapper = new Mapper() {
            @Override
            public double f(double x, double y) {
                int xi = Math.min(Math.max((int) x, 0), NX - 1);
                int yi = Math.min(Math.max((int) y, 0), NY - 1);
                return Math.min(terrain[xi][yi], NZ - 1);
            }
        };

        // Определяем диапазоны X и Y
        Range xRange = new Range(0, NX - 1);
        Range yRange = new Range(0, NY - 1);
        int steps = Math.min(NX, NY); // Количество шагов сетки

        // Создаем поверхность рельефа
        Shape surface = new SurfaceBuilder().orthonormal(new OrthonormalGrid(xRange, steps, yRange, steps), mapper);
        surface.setColorMapper(new ColorMapper(new ColorMapRainbow(), 0, NZ));
        surface.setWireframeDisplayed(true);
        surface.setWireframeColor(Color.BLACK);

        // Добавляем изолинии
        List<LineStrip> isolines = generateContourLines(terrain, NX, NY, NZ, 100);
        for (LineStrip isoline : isolines) {
            chart.getScene().getGraph().add(isoline);
        }

        chart.getScene().getGraph().add(surface);
        ChartLauncher.openChart(chart);
    }

    /**
     * Генерирует изолинии (контуры) через каждые `step` метров.
     */
    private static List<LineStrip> generateContourLines(double[][] terrain, int NX, int NY, int NZ, int step) {
        List<LineStrip> isolines = new ArrayList<>();

        for (int z = 0; z <= NZ; z += step) {
            LineStrip contour = new LineStrip();
            contour.setWireframeColor(Color.BLACK);

            for (int i = 0; i < NX - 1; i++) {
                for (int j = 0; j < NY - 1; j++) {
                    if ((terrain[i][j] <= z && terrain[i + 1][j] > z) ||
                            (terrain[i][j] > z && terrain[i + 1][j] <= z) ||
                            (terrain[i][j] <= z && terrain[i][j + 1] > z) ||
                            (terrain[i][j] > z && terrain[i][j + 1] <= z)) {

                        contour.add(new Coord3d(i, j, z));
                    }
                }
            }

            if (!contour.getPoints().isEmpty()) {
                isolines.add(contour);
            }
        }
        return isolines;
    }
}
