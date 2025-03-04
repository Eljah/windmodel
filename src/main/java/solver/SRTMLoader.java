package solver;

import org.geotools.referencing.GeodeticCalculator;

import javax.swing.*;
import java.awt.geom.Point2D;
import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

public class SRTMLoader {
    private static final int GRID_SIZE = 128;
    private static final double CYLINDER_RADIUS_RATIO = 0.25; // 1/4 ширины куба
    private static final double CYLINDER_HEIGHT_RATIO = 0.5;  // 1/2 высоты куба

    public static double[][] fetchSRTMData(double latitude, double longitude, double radiusKm) throws IOException {
        String filename = String.format("D:/srtm_%.6f_%.6f_%.1f.txt", latitude, longitude, radiusKm);
        File file = new File(filename);

        if (file.exists()) {
            int result = JOptionPane.showConfirmDialog(null, "Файл SRTM найден: " + filename + "\nЗагрузить из файла?", "Файл найден", JOptionPane.YES_NO_OPTION);
            if (result == JOptionPane.YES_OPTION) {
                return loadSRTMFromFile(filename);
            }
        }

        double[][] terrain = downloadSRTMData(latitude, longitude, radiusKm);
        saveSRTMToFile(filename, terrain);

        return terrain;
    }

    private static double[][] loadSRTMFromFile(String filename) throws IOException {
        double[][] terrain = new double[GRID_SIZE][GRID_SIZE];
        BufferedReader reader = new BufferedReader(new FileReader(filename));
        String line;
        int i = 0;
        while ((line = reader.readLine()) != null && i < GRID_SIZE) {
            String[] values = line.split("\\s+");
            for (int j = 0; j < Math.min(values.length, GRID_SIZE); j++) {
                terrain[i][j] = Double.parseDouble(values[j]);
            }
            i++;
        }
        reader.close();

        applyFakeCylinder(terrain);
        return terrain;
    }

    private static void saveSRTMToFile(String filename, double[][] terrain) throws IOException {
        BufferedWriter writer = new BufferedWriter(new FileWriter(filename));
        for (int i = 0; i < GRID_SIZE; i++) {
            for (int j = 0; j < GRID_SIZE; j++) {
                writer.write(terrain[i][j] + " ");
            }
            writer.newLine();
        }
        writer.close();
    }

    private static double[][] downloadSRTMData(double latitude, double longitude, double radiusKm) throws IOException {
        double[][] terrain = new double[GRID_SIZE][GRID_SIZE];
        double stepKm = (2 * radiusKm) / (GRID_SIZE - 1);

        GeodeticCalculator calculator = new GeodeticCalculator();
        HttpClient client = HttpClient.newHttpClient();
        JProgressBar progressBar = new JProgressBar(0, GRID_SIZE);
        JFrame frame = new JFrame("Загрузка SRTM...");
        frame.setSize(400, 100);
        frame.add(progressBar);
        frame.setVisible(true);

        for (int i = 0; i < GRID_SIZE; i++) {
            for (int j = 0; j < GRID_SIZE; j++) {
                double offsetX = (i - GRID_SIZE / 2) * stepKm;
                double offsetY = (j - GRID_SIZE / 2) * stepKm;

                calculator.setStartingGeographicPoint(longitude, latitude);
                calculator.setDirection(90, offsetY * 1000);
                Point2D destY = calculator.getDestinationGeographicPoint();

                calculator.setStartingGeographicPoint(destY.getX(), destY.getY());
                calculator.setDirection(0, offsetX * 1000);
                Point2D destX = calculator.getDestinationGeographicPoint();

                double lat = destX.getY();
                double lon = destX.getX();
                terrain[i][j] = fetchElevation(client, lat, lon);
            }
            progressBar.setValue(i);
        }
        frame.dispose();

        // Вставляем фейковый цилиндр в центр

        return terrain;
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

    private static double fetchElevation(HttpClient client, double lat, double lon) throws IOException {
        String url = "https://api.opentopodata.org/v1/srtm30m?locations=" + lat + "," + lon;
        HttpRequest request = HttpRequest.newBuilder().uri(URI.create(url)).GET().build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return Double.parseDouble(response.body().split("\"elevation\":")[1].split(",")[0]);
        } catch (Exception e) {
            return 0;
        }
    }
}
