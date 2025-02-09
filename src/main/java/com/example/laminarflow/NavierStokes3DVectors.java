package com.example.laminarflow;

import org.jzy3d.chart.AWTChart;
import org.jzy3d.chart.ChartLauncher;
import org.jzy3d.chart.factories.AWTChartFactory;
import org.jzy3d.maths.Coord3d;
import org.jzy3d.plot3d.rendering.canvas.Quality;
import org.jzy3d.plot3d.primitives.LineStrip;
import org.jzy3d.colors.Color;

import java.io.*;
import java.util.ArrayList;
import java.util.List;

public class NavierStokes3DVectors {
        public static void main(String[] args) {
            try {
                // Читаем данные точек и векторов скорости
                //List<LineStrip> velocityVectors = readVelocityData("D:\\Java\\paysoft\\windmodel\\NavierStokesBox3D\\grids\\stokes_cavity3d2_uvw_final_t001.dat");
                //D:\Java\paysoft\windmodel\NavierStokesBox3D\grids\stokes_cavity3d2_uvw01_00.dat
                //List<LineStrip> velocityVectors = readVelocityData("D:\\Java\\paysoft\\windmodel\\NavierStokesBox3D\\grids\\stokes_cavity3d2_uvw01_00.dat");
                //D:\Java\paysoft\windmodel\NavierStokesBox3D\grids\stokes_cavity3d2_uvw_final_t5.dat
                List<LineStrip> velocityVectors = readVelocityData("D:\\Java\\paysoft\\windmodel\\NavierStokesBox3D\\grids\\stokes_cavity3d2_uvw01_01.dat");

                // Создаем график
                AWTChart chart = (AWTChart) new AWTChartFactory().newChart(Quality.Nicest());
                for (LineStrip vector : velocityVectors) {
                    chart.getScene().add(vector);
                }

                // Отображение графика в окне
                ChartLauncher.openChart(chart);

            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        private static List<LineStrip> readVelocityData(String filePath) throws IOException {
            List<LineStrip> vectors = new ArrayList<>();
            BufferedReader reader = new BufferedReader(new FileReader(filePath));
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("VARIABLES") || line.startsWith("ZONE")) {
                    continue; // Игнорируем заголовки
                }
                String[] values = line.split("\\s+");
                if (values.length > 6) {
                    continue; // Пропускаем некорректные строки
                }
                try {
                    double x = Double.parseDouble(values[0]);
                    double y = Double.parseDouble(values[1]);
                    double z = Double.parseDouble(values[2]);
                    double u = Double.parseDouble(values[3]);
                    double v = Double.parseDouble(values[4]);
                    double w = Double.parseDouble(values[5]);

                    double speed = Math.sqrt(u * u + v * v + w * w);
                    float colorFactor = (float) Math.min(speed / 2.0, 1.0); // Нормализация скорости
                    Color vectorColor = new Color(colorFactor, 0, 1 - colorFactor); // От синего к красному

                    Coord3d start = new Coord3d(x, y, z);
                    Coord3d end = new Coord3d(x + u * 0.1, y + v * 0.1, z + w * 0.1); // Масштабирование вектора

                    LineStrip vector = new LineStrip();
                    vector.add(start);
                    vector.add(end);
                    vector.setColor(vectorColor);
                    vectors.add(vector);
                } catch (NumberFormatException e) {
                    // Игнорируем строки, содержащие некорректные данные
                }
            }
            reader.close();
            return vectors;
        }
    }
