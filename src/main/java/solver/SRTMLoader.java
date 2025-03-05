package solver;

import org.geotools.referencing.GeodeticCalculator;
import org.json.JSONArray;
import org.json.JSONObject;

import javax.swing.*;
import java.awt.geom.Point2D;
import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.TimeUnit;

public class SRTMLoader {
    private static final int GRID_SIZE = 128;
    private static final double CYLINDER_RADIUS_RATIO = 0.25; // 1/4 ширины куба
    private static final double CYLINDER_HEIGHT_RATIO = 0.5;  // 1/2 высоты куба
    private static final int BATCH_SIZE = 100;

    public static double[][] fetchSRTMData(double latitude, double longitude, double radiusKm, int NX, int NY, int NZ) throws IOException {
        String filename = String.format("D:/srtm_%.6f_%.6f_%.1f.txt", latitude, longitude, radiusKm);
        File file = new File(filename);

        if (file.exists()) {
            int result = JOptionPane.showConfirmDialog(null, "Файл SRTM найден: " + filename + "\nЗагрузить из файла?", "Файл найден", JOptionPane.YES_NO_OPTION);
            if (result == JOptionPane.YES_OPTION) {
                double[][] terrain = loadSRTMFromFile(filename, NX, NY, NZ);
                //applyFakeCylinder(terrain);
                return terrain;
            }
        }

        double[][] coordinates = generateCoordinateGrid(latitude, longitude, radiusKm, NX, NY);
        double[][] terrain = fetchSRTMData(coordinates, NX, NY, NZ);
        saveSRTMToFile(filename, terrain);
        //applyFakeCylinder(terrain);
        return terrain;
    }

    private static double[][] fetchSRTMData(double[][] coordinates, int NX, int NY, int NZ) {
        int totalPoints = coordinates.length;
        int totalBatches = (int) Math.ceil((double) totalPoints / BATCH_SIZE);
        double[][] elevations = new double[NX][NY];

        double maxElevation = Double.MIN_VALUE;
        double minElevation = Double.MAX_VALUE;

        HttpClient client = HttpClient.newHttpClient();
        JProgressBar progressBar = new JProgressBar(0, totalBatches);
        JFrame frame = new JFrame("Загрузка SRTM...");
        frame.setSize(400, 100);
        frame.add(progressBar);
        frame.setVisible(true);

        try {
            for (int batchIndex = 0; batchIndex < totalBatches; batchIndex++) {
                int start = batchIndex * BATCH_SIZE;
                int end = Math.min(start + BATCH_SIZE, totalPoints);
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
                        int gridX = (start + i) / NY;
                        int gridY = (start + i) % NY;
                        elevations[gridX][gridY] = result.optDouble("elevation", Double.NaN);

                        maxElevation = Math.max(maxElevation, elevations[gridX][gridY]);
                        minElevation = Math.min(minElevation, elevations[gridX][gridY]);
                    }
                } else {
                    throw new RuntimeException("Ошибка: " + response.statusCode() + " — " + response.body());
                }

                progressBar.setValue(batchIndex + 1);
                TimeUnit.MILLISECONDS.sleep(1000);
            }

            frame.dispose();

            // Масштабируем высоты так, чтобы они соответствовали высоте расчетного куба
            double heightScale = (NZ - 1) / (maxElevation - minElevation);
            for (int i = 0; i < NX; i++) {
                for (int j = 0; j < NY; j++) {
                    elevations[i][j] = (elevations[i][j] - minElevation) * heightScale;
                }
            }

            return elevations;
        } catch (Exception e) {
            e.printStackTrace();
            frame.dispose();
            return null;
        }
    }

    private static double[][] generateCoordinateGrid(double latitude, double longitude, double radiusKm, int NX, int NY) {
        double[][] coordinates = new double[NX * NY][2];
        double stepKm = (2 * radiusKm) / (Math.max(NX, NY) - 1);

        GeodeticCalculator calculator = new GeodeticCalculator();
        int index = 0;

        for (int i = 0; i < NX; i++) {
            for (int j = 0; j < NY; j++) {
                double offsetX = (i - NX / 2) * stepKm;
                double offsetY = (j - NY / 2) * stepKm;

                calculator.setStartingGeographicPoint(longitude, latitude);
                calculator.setDirection(90, -offsetY * 1000); // **Инвертируем Y**
                Point2D destY = calculator.getDestinationGeographicPoint();

                calculator.setStartingGeographicPoint(destY.getX(), destY.getY());
                calculator.setDirection(0, offsetX * 1000);
                Point2D destX = calculator.getDestinationGeographicPoint();

                coordinates[index][0] = destX.getY();
                coordinates[index][1] = destX.getX();
                index++;
            }
        }

        return coordinates;
    }

    private static double[][] loadSRTMFromFile(String filename, int NX, int NY, int NZ) throws IOException {
        double[][] terrain = new double[NX][NY];
        BufferedReader reader = new BufferedReader(new FileReader(filename));
        String line;
        int i = 0;

        while ((line = reader.readLine()) != null && i < NX) {
            String[] values = line.split("\\s+");
            for (int j = 0; j < Math.min(values.length, NY); j++) {
                terrain[i][j] = Double.parseDouble(values[j]);
            }
            i++;
        }
        reader.close();
        return terrain;
    }

    private static void saveSRTMToFile(String filename, double[][] terrain) throws IOException {
        BufferedWriter writer = new BufferedWriter(new FileWriter(filename));
        for (int i = 0; i < terrain.length; i++) {
            for (int j = 0; j < terrain[i].length; j++) {
                writer.write(terrain[i][j] + " ");
            }
            writer.newLine();
        }
        writer.close();
    }

    private static void applyFakeCylinder(double[][] terrain) {
        int centerX = GRID_SIZE / 2;
        int centerY = GRID_SIZE / 2;
        int cylinderRadius = (int) (GRID_SIZE * CYLINDER_RADIUS_RATIO);
        int cylinderHeight = (int) (GRID_SIZE * CYLINDER_HEIGHT_RATIO);

        for (int i = 0; i < GRID_SIZE; i++) {
            for (int j = 0; j < GRID_SIZE; j++) {
                int dx = i - centerX;
                int dy = j - centerY;
                double distance = Math.sqrt(dx * dx + dy * dy);

                if (distance <= cylinderRadius) {
                    terrain[i][j] = cylinderHeight; // Высота цилиндра
                }
            }
        }
    }
}
