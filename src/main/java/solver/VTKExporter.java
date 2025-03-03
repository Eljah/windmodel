package solver;

import java.io.FileWriter;
import java.io.IOException;

public class VTKExporter {
    public static void exportVTK(String filename, double[][][] u, double[][][] v, double[][][] w, double[][][] p, int NX, int NY, int NZ) {
        try (FileWriter writer = new FileWriter(filename)) {
            writer.write("# vtk DataFile Version 3.0\n");
            writer.write("Navier-Stokes simulation\n");
            writer.write("ASCII\n");
            writer.write("DATASET STRUCTURED_POINTS\n");
            writer.write("DIMENSIONS " + NX + " " + NY + " " + NZ + "\n");
            writer.write("SPACING 1 1 1\n");
            writer.write("ORIGIN 0 0 0\n");
            writer.write("POINT_DATA " + (NX * NY * NZ) + "\n");

            writer.write("SCALARS Pressure float 1\n");
            writer.write("LOOKUP_TABLE default\n");
            for (double[][] plane : p)
                for (double[] row : plane)
                    for (double val : row)
                        writer.write(val + "\n");

        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}
