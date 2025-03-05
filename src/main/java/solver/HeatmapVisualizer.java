package solver;

import org.jfree.chart.ChartFactory;
import org.jfree.chart.ChartPanel;
import org.jfree.chart.JFreeChart;
import org.jfree.chart.axis.NumberAxis;
import org.jfree.chart.plot.XYPlot;
import org.jfree.chart.renderer.PaintScale;
import org.jfree.chart.renderer.xy.XYBlockRenderer;
import org.jfree.chart.title.PaintScaleLegend;
import org.jfree.chart.ui.ApplicationFrame;
import org.jfree.chart.ui.RectangleEdge;
import org.jfree.chart.ui.RectangleInsets;
import org.jfree.data.xy.DefaultXYZDataset;
import org.jfree.data.xy.XYZDataset;

import javax.swing.*;
import java.awt.*;

public class HeatmapVisualizer extends JFrame {
    private DefaultXYZDataset datasetMiddle, datasetBottom, datasetTop;
    private JFreeChart chartMiddle, chartBottom, chartTop;
    private int iteration = 0; // Текущая итерация

    public HeatmapVisualizer(String title, double[][][] u, double[][][] v, double[][][] w, double inletVelocity) {
        super(title);
        this.datasetTop = new DefaultXYZDataset();
        this.datasetMiddle = new DefaultXYZDataset();
        this.datasetBottom = new DefaultXYZDataset();

        this.chartTop = createChart(datasetTop, "Velocity Heatmap (Top of Cube)", inletVelocity);
        this.chartMiddle = createChart(datasetMiddle, "Velocity Heatmap (Middle of Cube)", inletVelocity);
        this.chartBottom = createChart(datasetBottom, "Velocity Heatmap (Bottom Layer)", inletVelocity);

        updateDataset(u, v, w, 0); // Начальное заполнение

        setLayout(new GridLayout(2, 1)); // Две тепловые карты (сверху и снизу)
        add(new ChartPanel(chartTop));
        add(new ChartPanel(chartMiddle));
        add(new ChartPanel(chartBottom));

        pack();
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setVisible(true);
    }

    public void updateDataset(double[][][] u, double[][][] v, double[][][] w, int iteration) {
        this.iteration = iteration; // Запоминаем текущую итерацию
        updateSingleDataset(datasetTop, u, v, w, w[0][0].length - 2); // Середина куба
        updateSingleDataset(datasetMiddle, u, v, w, w[0][0].length / 2); // Середина куба
        updateSingleDataset(datasetBottom, u, v, w, 1); // Первый ряд узлов
        updateTitle();
        refreshChart();
    }

    private void updateSingleDataset(DefaultXYZDataset dataset, double[][][] u, double[][][] v, double[][][] w, int zLayer) {
        int NX = u.length;
        int NY = v[0].length;

        double[] xValues = new double[NX * NY];
        double[] yValues = new double[NX * NY];
        double[] zValues = new double[NX * NY]; // Скорость в узлах

        double maxVelocity = 0.0;
        int index = 0;

        for (int i = 0; i < NX; i++) {
            for (int j = 0; j < NY; j++) {
                double velocity = Math.sqrt(
                        u[i][j][zLayer] * u[i][j][zLayer] +
                                v[i][j][zLayer] * v[i][j][zLayer] +
                                w[i][j][zLayer] * w[i][j][zLayer]);

                xValues[index] = i;
                yValues[index] = j;
                zValues[index] = velocity;
                maxVelocity = Math.max(maxVelocity, velocity);
                index++;
            }
        }

        dataset.addSeries("Velocity Magnitude", new double[][]{xValues, yValues, zValues});
    }

    private void updateTitle() {
        chartTop.setTitle("Velocity Heatmap (Top of Cube) - Iteration: " + iteration);
        chartMiddle.setTitle("Velocity Heatmap (Middle of Cube) - Iteration: " + iteration);
        chartBottom.setTitle("Velocity Heatmap (Bottom Layer) - Iteration: " + iteration);
    }

    private void refreshChart() {
        chartTop.fireChartChanged();
        chartMiddle.fireChartChanged();
        chartBottom.fireChartChanged();
    }

    private JFreeChart createChart(XYZDataset dataset, String title, double inletVelocity) {
        JFreeChart chart = ChartFactory.createScatterPlot(
                title + " (Iteration: 0)",
                "X",
                "Y",
                dataset
        );

        XYPlot plot = (XYPlot) chart.getPlot();
        plot.setDomainPannable(true);
        plot.setRangePannable(true);

        XYBlockRenderer renderer = new XYBlockRenderer();
        PaintScale paintScale = new GradientPaintScale(0, inletVelocity, Color.BLUE, Color.RED);

        renderer.setPaintScale(paintScale);
        plot.setRenderer(renderer);

        NumberAxis xAxis = (NumberAxis) plot.getDomainAxis();
        xAxis.setLowerMargin(0.0);
        xAxis.setUpperMargin(0.0);

        NumberAxis yAxis = (NumberAxis) plot.getRangeAxis();
        yAxis.setLowerMargin(0.0);
        yAxis.setUpperMargin(0.0);

        PaintScaleLegend legend = new PaintScaleLegend(paintScale, new NumberAxis("Velocity Magnitude"));
        legend.setPosition(RectangleEdge.RIGHT);
        legend.setMargin(new RectangleInsets(5, 5, 5, 5));

        chart.addSubtitle(legend);
        return chart;
    }

    private static class GradientPaintScale implements PaintScale {
        private final double lowerBound, upperBound;
        private final Color colorMin, colorMax;

        public GradientPaintScale(double lower, double upper, Color min, Color max) {
            this.lowerBound = lower;
            this.upperBound = upper;
            this.colorMin = min;
            this.colorMax = max;
        }

        @Override
        public double getLowerBound() {
            return lowerBound;
        }

        @Override
        public double getUpperBound() {
            return upperBound;
        }

        @Override
        public Paint getPaint(double value) {
            if (Double.isNaN(value) || value < lowerBound) return Color.ORANGE;  // Обработка NaN
            if (value > upperBound) value = upperBound; // Ограничение

            double ratio = Math.min(1, Math.max(0, (value - lowerBound) / (upperBound - lowerBound)));
            int red = (int) (colorMin.getRed() + ratio * (colorMax.getRed() - colorMin.getRed()));
            int green = (int) (colorMin.getGreen() + ratio * (colorMax.getGreen() - colorMin.getGreen()));
            int blue = (int) (colorMin.getBlue() + ratio * (colorMax.getBlue() - colorMin.getBlue()));
            return new Color(red, green, blue);
        }
    }

    public static HeatmapVisualizer createAndShow(double[][][] u, double[][][] v, double[][][] w, double inletVelocity) {
        HeatmapVisualizer heatmap = new HeatmapVisualizer("Velocity Heatmap", u, v, w, inletVelocity);
        heatmap.pack();
        heatmap.setVisible(true);
        return heatmap;
    }
}
