package com.example.laminarflow;

import org.jzy3d.chart.AWTChart;
import org.jzy3d.chart.ChartLauncher;
import org.jzy3d.chart.factories.AWTChartComponentFactory;
import org.jzy3d.chart.factories.AWTChartFactory;
import org.jzy3d.colors.Color;
import org.jzy3d.maths.Coord3d;
import org.jzy3d.plot3d.rendering.canvas.Quality;
import org.jzy3d.plot3d.primitives.Scatter;
import org.jzy3d.plot3d.primitives.LineStrip;
import org.jzy3d.chart.controllers.mouse.camera.AWTCameraMouseController;

import java.io.*;
import java.util.ArrayList;
import java.util.List;

public class NavierStokes2DVisualization {
    public static void main(String[] args) {
        try {
            // Читаем данные скорости на высоте z = 0.1
            List<Coord3d> velocityData = readVelocityData("D:\\Java\\paysoft\\windmodel\\NavierStokesBox3D\\grids\\stokes_cavity3d2_uvw_final_t001.dat");
            List<Color> colorData = computeColorMapping(velocityData);

            // Создаем график
            AWTChart chart = (AWTChart) new AWTChartFactory().newChart(Quality.Intermediate());
            Scatter scatter = new Scatter(velocityData.toArray(new Coord3d[0]), colorData.toArray(new Color[0]));
            scatter.setWidth(3.0f);
            chart.getScene().add(scatter);

            // Добавляем стрелки скорости
            for (Coord3d coord : velocityData) {
                LineStrip arrow = new LineStrip();
                arrow.add(coord);
                arrow.add(new Coord3d(coord.x + 0.02, coord.y + 0.02, 0)); // Вектор скорости
                arrow.setColor(Color.BLACK);
                chart.getScene().add(arrow);
            }

            // Добавляем контроллер камеры
            new AWTCameraMouseController(chart);

            // Отображение графика в окне
            ChartLauncher.openChart(chart);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static List<Coord3d> readVelocityData(String filePath) throws IOException {
        List<Coord3d> points = new ArrayList<>();
        BufferedReader reader = new BufferedReader(new FileReader(filePath));
        String line;
        while ((line = reader.readLine()) != null) {
            String[] values = line.trim().split("\\s+");
            if (values.length >= 6) {
                double x = Double.parseDouble(values[0]);
                double y = Double.parseDouble(values[1]);
                double z = Double.parseDouble(values[2]);
                double u = Double.parseDouble(values[3]); // Проекция скорости по X
                double v = Double.parseDouble(values[4]); // Проекция скорости по Y

                if (Math.abs(z - 0.1) < 0.0001) {
                    points.add(new Coord3d(x + u * 0.01, y + v * 0.01, 0)); // Смещение по скорости
                }
            }
        }
        reader.close();
        return points;
    }

    private static List<Color> computeColorMapping(List<Coord3d> velocityData) {
        List<Color> colors = new ArrayList<>();
        double maxSpeed = 0;

        // Находим максимальную скорость для нормализации
        for (Coord3d coord : velocityData) {
            double speed = Math.sqrt(coord.x * coord.x + coord.y * coord.y);
            maxSpeed = Math.max(maxSpeed, speed);
        }

        // Присваиваем цвета
        for (Coord3d coord : velocityData) {
            double speed = Math.sqrt(coord.x * coord.x + coord.y * coord.y);
            float normSpeed = (float) (speed / maxSpeed); // Нормализация от 0 до 1
            colors.add(new Color(normSpeed, 0, 1 - normSpeed)); // От синего к красному
        }

        return colors;
    }
}
