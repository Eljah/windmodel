package com.example.laminarflow;

import org.jzy3d.chart.AWTChart;
import org.jzy3d.chart.ChartLauncher;
import org.jzy3d.chart.factories.AWTChartFactory;
import org.jzy3d.maths.Coord3d;
import org.jzy3d.plot3d.rendering.canvas.Quality;
import org.jzy3d.plot3d.primitives.Scatter;

import java.io.*;
import java.util.ArrayList;
import java.util.List;

public class NavierStokes3DPoints {
    public static void main(String[] args) {
        try {
            // Читаем данные точек, игнорируя заголовок
            List<Coord3d> pointData = readPointData("D:\\Java\\paysoft\\windmodel\\NavierStokesBox3D\\grids\\stokes_cavity3d2_uvw_final_t001.dat");

            // Создаем график
            AWTChart chart = (AWTChart) new AWTChartFactory().newChart(Quality.Intermediate());
            Scatter scatter = new Scatter(pointData.toArray(new Coord3d[0]));
            scatter.setWidth(3.0f);
            chart.getScene().add(scatter);

            // Отображение графика в окне
            ChartLauncher.openChart(chart);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static List<Coord3d> readPointData(String filePath) throws IOException {
        List<Coord3d> points = new ArrayList<>();
        BufferedReader reader = new BufferedReader(new FileReader(filePath));
        String line;
        boolean dataSection = false;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.startsWith("VARIABLES") || line.startsWith("ZONE")) {
                continue; // Игнорируем заголовки
            }
            String[] values = line.split("\\s+");
            if (values.length < 3 || values.length > 6) {
                continue; // Пропускаем некорректные строки
            }
            try {
                double x = Double.parseDouble(values[0]);
                double y = Double.parseDouble(values[1]);
                double z = Double.parseDouble(values[2]);
                points.add(new Coord3d(x, y, z));
            } catch (NumberFormatException e) {
                // Игнорируем строки, содержащие некорректные данные
            }
        }
        reader.close();
        return points;
    }
}
