package solver;


import javax.swing.*;
import java.io.IOException;

public class SRTMSolver {
    private static final int NX = 128, NY = 128, NZ = 128;

    public static void main(String[] args) {
        String input = JOptionPane.showInputDialog(null,
                "Введите координаты (широта, долгота) и радиус в км (через запятую):",
                "55.775824, 48.969630, 5");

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

        // Ввод параметров ветра
        String windInput = JOptionPane.showInputDialog(null,
                "Введите скорость ветра (м/с) и направление (градусы):",
                "10, 45");

        if (windInput == null || windInput.isEmpty()) {
            JOptionPane.showMessageDialog(null, "Вы ничего не ввели. Программа завершает работу.");
            return;
        }

        String[] windParts = windInput.split(",");
        if (windParts.length < 2) {
            JOptionPane.showMessageDialog(null, "Неправильный формат ввода. Используйте: скорость, угол.");
            return;
        }

        double windSpeed = Double.parseDouble(windParts[0].trim());
        double windDirection = Double.parseDouble(windParts[1].trim());

        try {
            double[][] terrain = SRTMLoader.fetchSRTMData(latitude, longitude, radiusKm, NX, NY, NZ);
            //TerrainVisualizer2.visualizeTerrainSurface(NX, NY, NZ, terrain);

            NavierStokesSolver solver = new NavierStokesSolver(windSpeed, windDirection, terrain);

            solver.solve(windSpeed, windDirection);

            // Экспортируем результаты
            //VTKExporter.exportVTK("output.vtk", solver.grid.getVelocityU(), solver.grid.getVelocityV(), solver.grid.getVelocityW(), solver.grid.getPressure(), 1024, 1024, 1024);

            // Визуализация тепловой карты скорости
//            HeatmapVisualizer.visualizeHeatmap(
//                    solver.grid.getVelocityU(),
//                    solver.grid.getVelocityV(),
//                    solver.grid.getVelocityW()
//            );

            // Визуализируем потоки ветра
            VectorFieldVisualizer.visualizeVectorField(solver.grid.getVelocityU(), solver.grid.getVelocityV(), solver.grid.getVelocityW());
            WindVisualizer.visualize(solver.grid.getVelocityU(), solver.grid.getVelocityV(), solver.grid.getVelocityW());

        } catch (IOException e) {
            JOptionPane.showMessageDialog(null, "Ошибка при загрузке SRTM: " + e.getMessage());
        }
    }
}
