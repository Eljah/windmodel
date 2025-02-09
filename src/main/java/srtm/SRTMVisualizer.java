package srtm;

import org.jzy3d.chart.AWTChart;
import org.jzy3d.chart.Chart;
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
import org.jzy3d.plot3d.primitives.Shape;
import org.jzy3d.plot3d.rendering.canvas.Quality;

import javax.swing.*;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.json.JSONArray;
import org.json.JSONObject;

public class SRTMVisualizer {
    public static void main(String[] args) {
        String input = JOptionPane.showInputDialog(null, "Введите координаты (широта, долгота) и радиус в км (через запятую):", "55.847638, 49.030111, 5");

        if (input == null || input.isEmpty()) {
            JOptionPane.showMessageDialog(null, "Вы ничего не ввели. Программа завершает работу.");
            return;
        }

        String[] parts = input.split(",");
        if (parts.length < 3) {
            JOptionPane.showMessageDialog(null, "Неправильный формат ввода. Используйте: широта, долгота, радиус.");
            return;
        }

        double latitude = Double.parseDouble(parts[0].trim());
        double longitude = Double.parseDouble(parts[1].trim());
        double radiusKm = Double.parseDouble(parts[2].trim());

        // Генерируем сетку координат вокруг заданной точки с шагом по радиусу
        int gridSize = 10;  // Сетка 10x10 координат
        double[][] coordinates = new double[gridSize * gridSize][2];
        double step = (radiusKm / 111) / gridSize;  // Перевод радиуса в шаг по градусам (приблизительно)

        for (int i = 0; i < gridSize; i++) {
            for (int j = 0; j < gridSize; j++) {
                coordinates[i * gridSize + j][0] = latitude + (i - gridSize / 2) * step;
                coordinates[i * gridSize + j][1] = longitude + (j - gridSize / 2) * step / Math.cos(Math.toRadians(latitude));
            }
        }

        // Получаем SRTM данные
        double[][] srtmData = fetchSRTMData(coordinates);
        if (srtmData == null) {
            JOptionPane.showMessageDialog(null, "Не удалось получить SRTM данные.");
            return;
        }

        // Обработка или визуализация данных srtmData
        JOptionPane.showMessageDialog(null, "Данные успешно загружены!");

        // Построение 3D-графика
        Chart chart = build3DChart(srtmData);
        ChartLauncher.openChart(chart);
    }

    public static double[][] fetchSRTMData(double[][] coordinates) {
        try {
            StringBuilder locations = new StringBuilder();
            for (double[] coord : coordinates) {
                if (locations.length() > 0) locations.append("|");
                locations.append(coord[0]).append(",").append(coord[1]);
            }

            JSONObject jsonRequest = new JSONObject();
            jsonRequest.put("locations", locations.toString());

            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.opentopodata.org/v1/srtm90m"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonRequest.toString()))
                    .build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                JSONObject jsonResponse = new JSONObject(response.body());
                JSONArray results = jsonResponse.getJSONArray("results");

                double[][] elevations = new double[coordinates.length][1];
                for (int i = 0; i < results.length(); i++) {
                    JSONObject result = results.getJSONObject(i);
                    elevations[i][0] = result.optDouble("elevation", Double.NaN);
                }
                return elevations;
            } else {
                throw new RuntimeException("Ошибка: " + response.statusCode() + " — " + response.body());
            }
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }


    // Метод для построения 3D-графика
    private static Chart build3DChart(double[][] srtmData) {
        int rows = srtmData.length;
        int cols = srtmData[0].length;

        Mapper mapper = new Mapper() {
            @Override
            public double f(double x, double y) {
                int xi = Math.min((int) x, rows - 1);
                int yi = Math.min((int) y, cols - 1);
                return srtmData[xi][yi];
            }
        };

        Range rangeX = new Range(0, rows);
        Range rangeY = new Range(0, cols);
        OrthonormalGrid grid = new OrthonormalGrid(rangeX, 100, rangeY, 100);

        Shape surface = new org.jzy3d.plot3d.builder.SurfaceBuilder().orthonormal(grid, mapper);
        surface.setColorMapper(new ColorMapper(new ColorMapRainbow(), surface.getBounds().getZmin(), surface.getBounds().getZmax()));
        surface.setWireframeDisplayed(true);
        surface.setWireframeColor(Color.BLACK);

        AWTChartFactory factory = new AWTChartFactory();
        Chart chart = (AWTChart) new AWTChartFactory().newChart(Quality.Advanced());
        chart.getScene().getGraph().add(surface);

        return chart;
    }


}
