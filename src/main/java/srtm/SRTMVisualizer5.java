package srtm;

import org.geotools.referencing.GeodeticCalculator;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jzy3d.chart.AWTChart;
import org.jzy3d.chart.ChartLauncher;
import org.jzy3d.chart.factories.AWTChartFactory;
import org.jzy3d.colors.Color;
import org.jzy3d.colors.ColorMapper;
import org.jzy3d.colors.colormaps.ColorMapRainbow;
import org.jzy3d.maths.Range;
import org.jzy3d.plot3d.builder.Mapper;
import org.jzy3d.plot3d.builder.SurfaceBuilder;
import org.jzy3d.plot3d.builder.concrete.OrthonormalGrid;
import org.jzy3d.plot3d.primitives.Shape;
import org.jzy3d.plot3d.rendering.canvas.Quality;

import javax.swing.*;
import java.awt.geom.Point2D;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.TimeUnit;

public class SRTMVisualizer5 {
    public static void main(String[] args) {
        String input = JOptionPane.showInputDialog(null,
                "Введите координаты (широта, долгота), радиус в км и плотность сетки (через запятую):",
                "55.847638, 49.030111, 5, 50");

        if (input == null || input.isEmpty()) {
            JOptionPane.showMessageDialog(null, "Вы ничего не ввели. Программа завершает работу.");
            return;
        }

        String[] parts = input.split(",");
        if (parts.length < 4) {
            JOptionPane.showMessageDialog(null, "Неправильный формат ввода. Используйте: широта, долгота, радиус, плотность.");
            return;
        }

        double latitude = Double.parseDouble(parts[0].trim());
        double longitude = Double.parseDouble(parts[1].trim());
        double radiusKm = Double.parseDouble(parts[2].trim());
        int density = Integer.parseInt(parts[3].trim());

        if (density < 10 || density > 200) {
            JOptionPane.showMessageDialog(null, "Плотность должна быть в пределах от 10 до 200.");
            return;
        }

        double[][] coordinates = generateCoordinateGrid(latitude, longitude, radiusKm, density);
        double[][] srtmData = fetchSRTMData(coordinates);

        if (srtmData == null) {
            JOptionPane.showMessageDialog(null, "Не удалось получить SRTM данные.");
            return;
        }

        AWTChart chart = build3DChartWithAnnotations(srtmData, latitude, longitude, radiusKm, density);
        ChartLauncher.openChart(chart);
    }

    private static double[][] generateCoordinateGrid(double latitude, double longitude, double radiusKm, int density) {
        double[][] coordinates = new double[density * density][2];
        double totalDistanceKm = 2 * radiusKm;
        double stepKm = totalDistanceKm / (density - 1);

        GeodeticCalculator calculator = new GeodeticCalculator();
        for (int i = 0; i < density; i++) {
            for (int j = 0; j < density; j++) {
                double offsetX = (i - density / 2) * stepKm;
                double offsetY = (j - density / 2) * stepKm;

                calculator.setStartingGeographicPoint(longitude, latitude);
                calculator.setDirection(90, offsetY * 1000);
                Point2D destY = calculator.getDestinationGeographicPoint();

                calculator.setStartingGeographicPoint(destY.getX(), destY.getY());
                calculator.setDirection(0, offsetX * 1000);
                Point2D destX = calculator.getDestinationGeographicPoint();

                coordinates[i * density + j][0] = destX.getY();
                coordinates[i * density + j][1] = destX.getX();
            }
        }
        return coordinates;
    }

    public static double[][] fetchSRTMData(double[][] coordinates) {
        int batchSize = 100;
        int totalBatches = (int) Math.ceil((double) coordinates.length / batchSize);
        double[][] elevations = new double[coordinates.length][1];

        HttpClient client = HttpClient.newHttpClient();

        JProgressBar progressBar = new JProgressBar(0, totalBatches);
        JFrame frame = new JFrame("Загрузка данных SRTM...");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(400, 100);
        frame.add(progressBar);
        frame.setVisible(true);

        try {
            for (int batchIndex = 0; batchIndex < totalBatches; batchIndex++) {
                int start = batchIndex * batchSize;
                int end = Math.min(start + batchSize, coordinates.length);
                StringBuilder locations = new StringBuilder();

                for (int i = start; i < end; i++) {
                    if (locations.length() > 0) locations.append("|");
                    locations.append(coordinates[i][0]).append(",").append(coordinates[i][1]);
                }

                JSONObject jsonRequest = new JSONObject();
                jsonRequest.put("locations", locations.toString());

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create("https://api.opentopodata.org/v1/srtm30m"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(jsonRequest.toString()))
                        .build();

                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

                if (response.statusCode() == 200) {
                    JSONObject jsonResponse = new JSONObject(response.body());
                    JSONArray results = jsonResponse.getJSONArray("results");

                    for (int i = 0; i < results.length(); i++) {
                        JSONObject result = results.getJSONObject(i);
                        elevations[start + i][0] = result.optDouble("elevation", Double.NaN);
                    }
                } else {
                    throw new RuntimeException("Ошибка: " + response.statusCode() + " — " + response.body());
                }

                progressBar.setValue(batchIndex + 1);
                TimeUnit.MILLISECONDS.sleep(1000);
            }

            frame.dispose();
            return elevations;

        } catch (Exception e) {
            e.printStackTrace();
            frame.dispose();
            return null;
        }
    }

    private static AWTChart build3DChartWithAnnotations(double[][] srtmData, double latitude, double longitude, double radiusKm, int density) {
        Mapper mapper = new Mapper() {
            @Override
            public double f(double x, double y) {
                int xi = (int) ((radiusKm - x) * (density - 1) / (2 * radiusKm));
                int yi = (int) ((y + radiusKm) * (density - 1) / (2 * radiusKm));
                xi = Math.min(Math.max(xi, 0), density - 1);
                yi = Math.min(Math.max(yi, 0), density - 1);
                return srtmData[xi * density + yi][0];
            }
        };

        Range rangeX = new Range((float) -radiusKm, (float) radiusKm);
        Range rangeY = new Range((float) -radiusKm, (float) radiusKm);
        OrthonormalGrid grid = new OrthonormalGrid(rangeX, density, rangeY, density);

        Shape surface = new SurfaceBuilder().orthonormal(grid, mapper);
        surface.setColorMapper(new ColorMapper(new ColorMapRainbow(), surface.getBounds().getZmin(), surface.getBounds().getZmax()));
        surface.setWireframeDisplayed(false);
        surface.setWireframeColor(Color.BLACK);

        AWTChartFactory factory = new AWTChartFactory();
        AWTChart chart = (AWTChart) factory.newChart(Quality.Advanced());
        chart.getScene().getGraph().add(surface);

        chart.getAxisLayout().setXAxisLabel("X (км, инвертирован)");
        chart.getAxisLayout().setYAxisLabel("Y (км)");
        chart.getAxisLayout().setZAxisLabel("Высота (м)");

        return chart;
    }
}
