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
import org.jzy3d.maths.Coord3d;
import org.jzy3d.maths.Range;
import org.jzy3d.plot3d.builder.Mapper;
import org.jzy3d.plot3d.builder.SurfaceBuilder;
import org.jzy3d.plot3d.builder.concrete.OrthonormalGrid;
import org.jzy3d.plot3d.primitives.LineStrip;
import org.jzy3d.plot3d.primitives.Point;
import org.jzy3d.plot3d.primitives.Shape;
import org.jzy3d.plot3d.rendering.canvas.Quality;
import org.jzy3d.plot3d.text.drawable.DrawableText;

import javax.swing.*;
import java.awt.geom.Point2D;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.*;
import java.util.concurrent.TimeUnit;

public class SRTMVisualizer9 {
    public static void main(String[] args) {
        String input = JOptionPane.showInputDialog(null,
                "Введите координаты (широта, долгота), радиус в км, плотность сетки и шаг высот изогипс (через запятую):",
                "55.847638, 49.030111, 5, 50, 10");

        if (input == null || input.isEmpty()) {
            JOptionPane.showMessageDialog(null, "Вы ничего не ввели. Программа завершает работу.");
            return;
        }

        String[] parts = input.split(",");
        if (parts.length < 5) {
            JOptionPane.showMessageDialog(null, "Неправильный формат ввода. Используйте: широта, долгота, радиус, плотность, шаг высот.");
            return;
        }

        double latitude = Double.parseDouble(parts[0].trim());
        double longitude = Double.parseDouble(parts[1].trim());
        double radiusKm = Double.parseDouble(parts[2].trim());
        int density = Integer.parseInt(parts[3].trim());
        int contourStep = Integer.parseInt(parts[4].trim());

        if (density < 10 || density > 200) {
            JOptionPane.showMessageDialog(null, "Плотность должна быть в пределах от 10 до 200.");
            return;
        }

        if (contourStep <= 0) {
            JOptionPane.showMessageDialog(null, "Шаг высот должен быть больше 0.");
            return;
        }

        double[][] coordinates = generateCoordinateGrid(latitude, longitude, radiusKm, density);
        double[][] srtmData = fetchSRTMData(coordinates);

        if (srtmData == null) {
            JOptionPane.showMessageDialog(null, "Не удалось получить SRTM данные.");
            return;
        }

        AWTChart chart = build3DChartWithAnnotations(srtmData, latitude, longitude, radiusKm, density, contourStep);
        ChartLauncher.openChart(chart);
    }

    private static AWTChart build3DChartWithAnnotations(double[][] srtmData, double latitude, double longitude, double radiusKm, int density, int contourStep) {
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

        AWTChartFactory factory = new AWTChartFactory();
        AWTChart chart = (AWTChart) factory.newChart(Quality.Advanced());
        chart.getScene().getGraph().add(surface);

        chart.getAxisLayout().setXAxisLabel("X (км, инвертирован)");
        chart.getAxisLayout().setYAxisLabel("Y (км)");
        chart.getAxisLayout().setZAxisLabel("Высота (м)");

        Shape contourShape = generateContours(chart, mapper, rangeX, rangeY, density, contourStep);
        chart.getScene().getGraph().add(contourShape);

        return chart;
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


    private static Map<List<LineStrip>, Integer> buildContourChains(Map<Integer, List<LineStrip>> contours) {
        Map<List<LineStrip>, Integer> contourChains = new HashMap<>();

        for (Map.Entry<Integer, List<LineStrip>> entry : contours.entrySet()) {
            int z = entry.getKey();
            List<LineStrip> contourList = entry.getValue();
            Set<LineStrip> visited = new HashSet<>();

            for (LineStrip contour : contourList) {
                if (!visited.contains(contour)) {
                    List<LineStrip> chain = new ArrayList<>();
                    buildChainRecursive(contour, contourList, chain, visited);
                    contourChains.put(chain, z);  // Добавляем цепочку как ключ, а z как значение
                }
            }
        }

        return contourChains;
    }

    private static void buildChainRecursive(LineStrip current, List<LineStrip> contours, List<LineStrip> chain, Set<LineStrip> visited) {
        visited.add(current);
        chain.add(current);

        Coord3d currentEnd = current.getPoints().get(current.getPoints().size() - 1).getCoord();

        for (LineStrip other : contours) {
            if (!visited.contains(other)) {
                Coord3d otherStart = other.getPoints().get(0).getCoord();
                Coord3d otherEnd = other.getPoints().get(other.getPoints().size() - 1).getCoord();

                if (currentEnd.distance(otherStart) < 0.1) {
                    buildChainRecursive(other, contours, chain, visited);
                    return;
                } else if (currentEnd.distance(otherEnd) < 0.1) {
                    LineStrip reversedOther = reverseLineStrip(other);
                    buildChainRecursive(reversedOther, contours, chain, visited);
                    return;
                }
            }
        }
    }

    private static LineStrip reverseLineStrip(LineStrip line) {
        LineStrip reversedLine = new LineStrip();
        for (int i = line.getPoints().size() - 1; i >= 0; i--) {
            reversedLine.add(line.getPoints().get(i));
        }
        reversedLine.setWireframeWidth(line.getWireframeWidth());
        reversedLine.setColor(line.getColor());
        return reversedLine;
    }

    private static boolean isClosedChain(List<LineStrip> chain) {
        if (chain.isEmpty()) {
            return false;
        }

        Coord3d firstCoord = chain.get(0).getPoints().get(0).getCoord();
        Coord3d lastCoord = chain.get(chain.size() - 1).getPoints().get(chain.get(chain.size() - 1).getPoints().size() - 1).getCoord();

        return firstCoord.distance(lastCoord) < 0.1;
    }

    private static Shape generateContours(AWTChart chart, Mapper mapper, Range rangeX, Range rangeY, int density, int contourStep) {
        Shape contourShape = new Shape();
        contourShape.setWireframeDisplayed(true);
        contourShape.setWireframeColor(Color.ORANGE);

        Map<Integer, List<LineStrip>> contours = new HashMap<>();

        double[][] values = new double[density][density];
        for (int i = 0; i < density; i++) {
            for (int j = 0; j < density; j++) {
                float x = rangeX.getMax() - i * rangeX.getRange() / (density - 1);
                float y = rangeY.getMin() + j * rangeY.getRange() / (density - 1);
                values[i][j] = mapper.f(x, y);
            }
        }

        for (int z = 0; z <= getMaxValue(values); z += contourStep) {
            List<LineStrip> contourList = new ArrayList<>();

            for (int i = 0; i < density - 1; i++) {
                for (int j = 0; j < density - 1; j++) {
                    LineStrip contourLine = new LineStrip();
                    contourLine.setWireframeWidth(1.5f);
                    contourLine.setColor(Color.ORANGE);

                    addMarchingSquaresContour(values, i, j, z, rangeX, rangeY, density, contourLine, true);
                    if (contourLine.getPoints().size() > 1) {
                        contourList.add(contourLine);
                    }
                }
            }

            contours.put(z, contourList);
        }

        Map<List<LineStrip>, Integer> contourChains = buildContourChains(contours);

        for (Map.Entry<List<LineStrip>, Integer> entry : contourChains.entrySet()) {
            List<LineStrip> chain = entry.getKey();
            int z = entry.getValue();

            for (LineStrip contour : chain) {
                contourShape.add(contour);
            }

            if (isClosedChain(chain) || chain.size() == 1) {
                LineStrip longestLine = findLongestLine(chain);
                Point midPoint = longestLine.getPoints().get(longestLine.getPoints().size() / 2);
                addContourLabel(chart, midPoint.getCoord(), z);
            }
        }

        return contourShape;
    }


    private static LineStrip findLongestLine(List<LineStrip> chain) {
        LineStrip longest = null;
        int maxPoints = 0;
        for (LineStrip contour : chain) {
            if (contour.getPoints().size() > maxPoints) {
                maxPoints = contour.getPoints().size();
                longest = contour;
            }
        }
        return longest;
    }


    private static void addMarchingSquaresContour(double[][] values, int i, int j, int z, Range rangeX, Range rangeY, int density, LineStrip contourLine, boolean invertX) {
        double v1 = values[i][j];
        double v2 = values[i + 1][j];
        double v3 = values[i + 1][j + 1];
        double v4 = values[i][j + 1];

        int caseIndex = 0;
        if (v1 >= z) caseIndex |= 1;
        if (v2 >= z) caseIndex |= 2;
        if (v3 >= z) caseIndex |= 4;
        if (v4 >= z) caseIndex |= 8;

        if (caseIndex == 0 || caseIndex == 15) {
            return;
        }

        Coord3d p1 = interpolatePoint(i, j, i + 1, j, v1, v2, z, rangeX, rangeY, density, invertX);
        Coord3d p2 = interpolatePoint(i + 1, j, i + 1, j + 1, v2, v3, z, rangeX, rangeY, density, invertX);
        Coord3d p3 = interpolatePoint(i + 1, j + 1, i, j + 1, v3, v4, z, rangeX, rangeY, density, invertX);
        Coord3d p4 = interpolatePoint(i, j + 1, i, j, v4, v1, z, rangeX, rangeY, density, invertX);

        switch (caseIndex) {
            case 1: case 14: contourLine.add(p1); contourLine.add(p4); break;
            case 2: case 13: contourLine.add(p1); contourLine.add(p2); break;
            case 3: case 12: contourLine.add(p2); contourLine.add(p4); break;
            case 4: case 11: contourLine.add(p2); contourLine.add(p3); break;
            case 5: case 10: contourLine.add(p1); contourLine.add(p2); contourLine.add(p3); contourLine.add(p4); break;
            case 6: case 9: contourLine.add(p1); contourLine.add(p3); break;
            case 7: case 8: contourLine.add(p3); contourLine.add(p4); break;
        }
    }

    private static Coord3d interpolatePoint(int i1, int j1, int i2, int j2, double v1, double v2, int z, Range rangeX, Range rangeY, int density, boolean invertX) {
        float t = (float) ((z - v1) / (v2 - v1));
        float x1 = rangeX.getMin() + i1 * rangeX.getRange() / (density - 1);
        float y1 = rangeY.getMin() + j1 * rangeY.getRange() / (density - 1);
        float x2 = rangeX.getMin() + i2 * rangeX.getRange() / (density - 1);
        float y2 = rangeY.getMin() + j2 * rangeY.getRange() / (density - 1);

        float x = x1 + t * (x2 - x1);
        float y = y1 + t * (y2 - y1);

        if (invertX) {
            x = rangeX.getMax() - (x - rangeX.getMin());
        }

        return new Coord3d(x, y, 0);
    }

    private static void addContourLabel(AWTChart chart, Coord3d position, int elevation) {
        String label = elevation + " m";
        DrawableText text = new DrawableText(label, position, Color.ORANGE);
        chart.getScene().getGraph().add(text);
    }


    private static double getMaxValue(double[][] values) {
        double max = Double.MIN_VALUE;
        for (double[] row : values) {
            for (double v : row) {
                max = Math.max(max, v);
            }
        }
        return max;
    }



}
