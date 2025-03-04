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

import java.awt.*;

public class HeatmapVisualizer extends ApplicationFrame {
    private DefaultXYZDataset dataset;
    private JFreeChart chart;
    private int iteration = 0; // Текущая итерация

    public HeatmapVisualizer(String title, double[][][] u, double[][][] v, double[][][] w) {
        super(title);
        this.dataset = new DefaultXYZDataset();
        this.chart = createChart(dataset);

        updateDataset(u, v, w, 0); // Начальное заполнение

        ChartPanel panel = new ChartPanel(chart);
        panel.setMouseWheelEnabled(true);
        setContentPane(panel);
    }

    public void updateDataset(double[][][] u, double[][][] v, double[][][] w, int iteration) {
        this.iteration = iteration; // Запоминаем текущую итерацию
        int NX = u.length;
        int NY = v[0].length;
        int middleZ = w[0][0].length / 2; // середина высоты куба

        double[] xValues = new double[NX * NY];
        double[] yValues = new double[NX * NY];
        double[] zValues = new double[NX * NY]; // Скорость в узлах

        double maxVelocity = 0.0;
        int index = 0;

        for (int i = 0; i < NX; i++) {
            for (int j = 0; j < NY; j++) {
                double velocity = Math.sqrt(
                        u[i][j][middleZ] * u[i][j][middleZ] +
                                v[i][j][middleZ] * v[i][j][middleZ] +
                                w[i][j][middleZ] * w[i][j][middleZ]);

                xValues[index] = i;
                yValues[index] = j;
                zValues[index] = velocity;
                maxVelocity = Math.max(maxVelocity, velocity);
                index++;
            }
        }

        dataset.addSeries("Velocity Magnitude", new double[][]{xValues, yValues, zValues});
        updateTitle();
        refreshChart();
    }

    private void updateTitle() {
        chart.setTitle("2D Velocity Heatmap (Iteration: " + iteration + ")");
    }

    private void refreshChart() {
        chart.fireChartChanged(); // Обновление графика
    }

    private JFreeChart createChart(XYZDataset dataset) {
        JFreeChart chart = ChartFactory.createScatterPlot(
                "2D Velocity Heatmap (Iteration: 0)", // Начальный заголовок
                "X",
                "Y",
                dataset
        );

        XYPlot plot = (XYPlot) chart.getPlot();
        plot.setDomainPannable(true);
        plot.setRangePannable(true);

        XYBlockRenderer renderer = new XYBlockRenderer();
        PaintScale paintScale = new GradientPaintScale(0, 1, Color.BLUE, Color.RED);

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
            double ratio = Math.min(1, Math.max(0, (value - lowerBound) / (upperBound - lowerBound)));
            int red = (int) (colorMin.getRed() + ratio * (colorMax.getRed() - colorMin.getRed()));
            int green = (int) (colorMin.getGreen() + ratio * (colorMax.getGreen() - colorMin.getGreen()));
            int blue = (int) (colorMin.getBlue() + ratio * (colorMax.getBlue() - colorMin.getBlue()));
            return new Color(red, green, blue);
        }
    }

    public static HeatmapVisualizer createAndShow(double[][][] u, double[][][] v, double[][][] w) {
        HeatmapVisualizer heatmap = new HeatmapVisualizer("Velocity Heatmap", u, v, w);
        heatmap.pack();
        heatmap.setVisible(true);
        return heatmap;
    }
}
