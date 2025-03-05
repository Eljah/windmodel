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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

public class TerrainVisualizer3 {
    private static AWTChart chart;
    private static List<LineStrip> vectorLayer = new ArrayList<>();
    private static ExecutorService executor = Executors.newSingleThreadExecutor();

    private static final Logger logger = Logger.getLogger(TerrainVisualizer3.class.getName());

    public static void visualizeTerrainWithVectors(int NX, int NY, int NZ, double[][] terrain, double[][][] u, double[][][] v, double[][][] w) {
        AWTChartFactory factory = new AWTChartFactory();
        chart = (AWTChart) factory.newChart(Quality.Advanced());

        Mapper mapper = new Mapper() {
            @Override
            public double f(double x, double y) {
                int xi = (int) Math.min(Math.max(x, 0.0), NX - 1);
                int yi = (int) Math.min(Math.max(y, 0.0), NY - 1);
                return Math.min(terrain[xi][yi], NZ - 1);
            }
        };



        Range xRange = new Range(0, NX - 1);
        Range yRange = new Range(0, NY - 1);
        int steps = Math.min(NX, NY);

        Shape surface = new SurfaceBuilder().orthonormal(new OrthonormalGrid(xRange, steps, yRange, steps), mapper);
        surface.setColorMapper(new ColorMapper(new ColorMapRainbow(), 0, NZ));
        surface.setWireframeDisplayed(true);
        surface.setWireframeColor(Color.BLACK);

        List<LineStrip> isolines = generateContourLines(terrain, NX, NY, NZ, 100);
        isolines.forEach(chart.getScene().getGraph()::add);

        addVelocityVectors(terrain, u, v, w, NX, NY, NZ, 0);
        chart.getScene().getGraph().add(surface);
        //chart.open();
        ChartLauncher.openChart(chart);
    }

    /**
     * **Обновляет вектора скорости в отдельном потоке**.
     * Работает асинхронно, чтобы не тормозить вычисления.
     */
    public static void updateVectors(double[][] terrain, double[][][] u, double[][][] v, double[][][] w, int NX, int NY, int NZ, int iteration) {
        executor.submit(() -> {
            vectorLayer.forEach(chart.getScene().getGraph()::remove);
            vectorLayer.clear();

            addVelocityVectors(terrain, u, v, w, NX, NY, NZ, iteration);

            chart.setAxeDisplayed(true);
            //chart.getView().setTitle("Flow Simulation - Iteration " + iteration);
            //chart.render();
            ChartLauncher.openChart(chart);
        });
    }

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

    /**
     * **Добавляет вектора скорости** (теперь реже, чтобы уменьшить нагрузку).
     */
    private static void addVelocityVectors(double[][] terrain, double[][][] u, double[][][] v, double[][][] w, int NX, int NY, int NZ, int iteration) {
        int step = Math.max(1, NX / 32); // Еще реже вектора
        double scale = 1.0 / 6; // Уменьшаем длину векторов

        for (int i = 0; i < NX; i += step) {
            for (int j = 0; j < NY; j += step) {
                int z = (int) Math.min(NZ - 1, terrain[i][j]) + 1;
                if (z >= NZ - 1) continue;

                LineStrip vector = addVector(i, j, z, u[i][j][z], v[i][j][z], w[i][j][z], scale);
                vectorLayer.add(vector);

                chart.getScene().getGraph().add(vector);
            }
        }
        logger.info("Adding vectors to visualize fopr iteration "+iteration);
    }

    private static LineStrip addVector(int x, int y, int z, double ux, double vy, double wz, double scale) {
        double velocityMagnitude = Math.sqrt(ux * ux + vy * vy + wz * wz);
        Color color = getColorByVelocity(velocityMagnitude);

        LineStrip vector = new LineStrip();
        vector.add(new Coord3d(x, y, z));
        vector.add(new Coord3d(x + ux * scale, y + vy * scale, z + wz * scale));
        vector.setWireframeColor(color);

        return vector;
    }

    private static Color getColorByVelocity(double velocity) {
//        if (velocity < 0.1) return Color.BLUE;
//        if (velocity < 0.5) return Color.CYAN;
//        if (velocity < 1.0) return Color.GREEN;
//        if (velocity < 2.0) return Color.YELLOW;
        return Color.RED;
    }
}
