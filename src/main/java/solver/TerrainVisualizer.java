package solver;

import org.jzy3d.chart.AWTChart;
import org.jzy3d.chart.ChartLauncher;
import org.jzy3d.chart.factories.AWTChartFactory;
import org.jzy3d.colors.Color;
import org.jzy3d.maths.Coord3d;
import org.jzy3d.plot3d.primitives.Scatter;
import org.jzy3d.plot3d.rendering.canvas.Quality;

import java.util.ArrayList;
import java.util.List;

public class TerrainVisualizer {
    public static void visualizeTerrain(int NX, int NY, int NZ, double[][] terrain) {
        AWTChartFactory factory = new AWTChartFactory();
        AWTChart chart = (AWTChart) factory.newChart(Quality.Advanced());

        List<Coord3d> coordList = new ArrayList<>();
        List<Color> colorList = new ArrayList<>();

        for (int i = 0; i < NX; i++) {
            for (int j = 0; j < NY; j++) {
                int terrainHeight = (int) Math.min(NZ - 1, terrain[i][j]); // Ограничиваем высоту
                for (int k = 0; k < NZ; k++) {


                    // Если точка ниже рельефа, окрашиваем в серый (земля)
                    if (k <= terrainHeight) {
                        coordList.add(new Coord3d(i, j, k));
                        colorList.add(Color.GRAY);
                    }
                    // Если выше рельефа, прозрачный синий (воздух)
                    else {
                        //coordList.add(new Coord3d(i, j, k));
                        //colorList.add(new Color(0, 0, 1, 0.2f));
                    }
                }
            }
        }

        // Преобразуем списки в массивы
        Coord3d[] coordinates = coordList.toArray(new Coord3d[0]);
        Color[] colors = colorList.toArray(new Color[0]);

        // Теперь используем правильный конструктор Scatter
        Scatter scatter = new Scatter(coordinates, colors);
        chart.getScene().getGraph().add(scatter);
        ChartLauncher.openChart(chart);
    }
}
