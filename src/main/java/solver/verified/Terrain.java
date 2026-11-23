package solver.verified;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A rectangular, uniformly spaced DEM in physical metres.
 * x increases eastward, y northward; heights are never normalised.
 * The CSV schema is ix,iy,x_m,y_m,latitude,longitude,elevation_m.
 */
public final class Terrain {
    private static final String HEADER = "ix,iy,x_m,y_m,latitude,longitude,elevation_m";
    private static final double POSITION_TOLERANCE = 1.0e-6;
    private static final double GEO_TOLERANCE = 2.0e-9;

    public final int nx, ny;
    public final double minX, maxX, minY, maxY;
    public final double centerLat, centerLon;
    public final double metersPerDegreeLat, metersPerDegreeLon;

    /** The first index is y, the second x; callers cannot mutate the DEM. */
    private final double[][] heights;

    private Terrain(double minX, double maxX, double minY, double maxY,
                    double centerLat, double centerLon,
                    double metersPerDegreeLat, double metersPerDegreeLon,
                    double[][] heights) {
        this.heights = heights;
        this.ny = heights.length;
        this.nx = heights[0].length;
        this.minX = minX;
        this.maxX = maxX;
        this.minY = minY;
        this.maxY = maxY;
        this.centerLat = centerLat;
        this.centerLon = centerLon;
        this.metersPerDegreeLat = metersPerDegreeLat;
        this.metersPerDegreeLon = metersPerDegreeLon;
    }

    /**
     * Loads every node and rejects incomplete grids, repeated nodes, non-finite
     * values, inconsistent geographic coordinates and nonuniform spacing.
     * Rows in the file may appear in any order. No fallback DEM is substituted.
     */
    public static Terrain load(Path path) throws IOException {
        List<Node> nodes = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        int largestX = -1;
        int largestY = -1;
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String header = reader.readLine();
            if (header != null && header.startsWith("\uFEFF")) {
                header = header.substring(1);
            }
            if (header == null || !HEADER.equals(header.trim())) {
                throw new IOException(path + ": expected CSV header " + HEADER);
            }
            String line;
            int lineNumber = 1;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.trim().isEmpty()) {
                    continue;
                }
                String[] fields = line.split(",", -1);
                if (fields.length != 7) {
                    throw invalid(path, lineNumber, "expected exactly seven CSV fields");
                }
                Node node;
                try {
                    node = new Node(Integer.parseInt(fields[0].trim()),
                            Integer.parseInt(fields[1].trim()),
                            Double.parseDouble(fields[2].trim()),
                            Double.parseDouble(fields[3].trim()),
                            Double.parseDouble(fields[4].trim()),
                            Double.parseDouble(fields[5].trim()),
                            Double.parseDouble(fields[6].trim()));
                } catch (NumberFormatException ex) {
                    throw invalid(path, lineNumber, "invalid numeric field", ex);
                }
                if (node.ix < 0 || node.iy < 0) {
                    throw invalid(path, lineNumber, "indices must be nonnegative");
                }
                if (!finite(node.x, node.y, node.lat, node.lon, node.height)) {
                    throw invalid(path, lineNumber, "all coordinates and heights must be finite");
                }
                if (Math.abs(node.lat) > 90.0 || Math.abs(node.lon) > 180.0) {
                    throw invalid(path, lineNumber, "geographic coordinates are outside WGS84 ranges");
                }
                long key = ((long) node.iy << 32) | (node.ix & 0xffffffffL);
                if (!seen.add(key)) {
                    throw invalid(path, lineNumber, "duplicate node (" + node.ix + "," + node.iy + ")");
                }
                nodes.add(node);
                largestX = Math.max(largestX, node.ix);
                largestY = Math.max(largestY, node.iy);
            }
        }
        long countX = (long) largestX + 1L;
        long countY = (long) largestY + 1L;
        if (countX < 2L || countY < 2L || countX * countY != nodes.size()) {
            throw new IOException(path + ": need a complete rectangular grid with at least 2 x 2 nodes; got "
                    + nodes.size() + " nodes for " + countX + " x " + countY);
        }
        // The complete-rectangle check also bounds both dimensions by nodes.size().
        int nx = (int) countX;
        int ny = (int) countY;
        Node[][] grid = new Node[ny][nx];
        for (Node node : nodes) {
            grid[node.iy][node.ix] = node;
        }
        double minX = grid[0][0].x;
        double maxX = grid[0][nx - 1].x;
        double minY = grid[0][0].y;
        double maxY = grid[ny - 1][0].y;
        if (!(maxX > minX) || !(maxY > minY)
                || !finite(maxX - minX, maxY - minY)) {
            throw new IOException(path + ": x and y must increase with their indices and have finite spans");
        }
        double dx = (maxX - minX) / (nx - 1);
        double dy = (maxY - minY) / (ny - 1);
        double lowLat = grid[0][0].lat;
        double highLat = grid[ny - 1][0].lat;
        double lowLon = grid[0][0].lon;
        double highLon = grid[0][nx - 1].lon;
        if (!(highLat > lowLat) || !(highLon > lowLon)) {
            throw new IOException(path + ": latitude must increase northward and longitude eastward");
        }
        double metersPerDegreeLat = (maxY - minY) / (highLat - lowLat);
        double metersPerDegreeLon = (maxX - minX) / (highLon - lowLon);
        if (!finite(dx, dy, metersPerDegreeLat, metersPerDegreeLon)
                || !(dx > 0.0) || !(dy > 0.0)) {
            throw new IOException(path + ": invalid coordinate spacing or geographic scale");
        }
        double[][] heights = new double[ny][nx];
        for (int iy = 0; iy < ny; iy++) {
            for (int ix = 0; ix < nx; ix++) {
                Node node = grid[iy][ix];
                double expectedX = minX + ix * dx;
                double expectedY = minY + iy * dy;
                double expectedLat = lowLat + iy * (highLat - lowLat) / (ny - 1);
                double expectedLon = lowLon + ix * (highLon - lowLon) / (nx - 1);
                if (Math.abs(node.x - expectedX) > POSITION_TOLERANCE
                        || Math.abs(node.y - expectedY) > POSITION_TOLERANCE) {
                    throw new IOException(path + ": nonuniform or inconsistent x/y at node (" + ix + "," + iy + ")");
                }
                if (Math.abs(node.lat - expectedLat) > GEO_TOLERANCE
                        || Math.abs(node.lon - expectedLon) > GEO_TOLERANCE) {
                    throw new IOException(path + ": inconsistent geographic coordinates at node (" + ix + "," + iy + ")");
                }
                heights[iy][ix] = node.height;
            }
        }
        return new Terrain(minX, maxX, minY, maxY,
                lowLat + 0.5 * (highLat - lowLat),
                lowLon + 0.5 * (highLon - lowLon),
                metersPerDegreeLat, metersPerDegreeLon, heights);
    }

    /** Creates an explicitly requested four-node plane for verification tests. */
    public static Terrain flat(double minX, double maxX, double minY, double maxY, double height) {
        if (!finite(minX, maxX, minY, maxY, height, maxX - minX, maxY - minY)
                || !(maxX > minX) || !(maxY > minY)) {
            throw new IllegalArgumentException("Flat terrain needs finite increasing bounds and a finite height");
        }
        return new Terrain(minX, maxX, minY, maxY, 0.0, 0.0,
                110574.27582159435, 111319.49079327358,
                new double[][] {{height, height}, {height, height}});
    }

    /** Bilinear elevation in metres; only roundoff within 1 micrometre is clamped. */
    public double elevation(double x, double y) {
        checkCoordinate(x, minX, maxX, "x");
        checkCoordinate(y, minY, maxY, "y");
        double gx = (Math.max(minX, Math.min(maxX, x)) - minX) / (maxX - minX) * (nx - 1);
        double gy = (Math.max(minY, Math.min(maxY, y)) - minY) / (maxY - minY) * (ny - 1);
        int ix = Math.min(nx - 2, (int) Math.floor(gx));
        int iy = Math.min(ny - 2, (int) Math.floor(gy));
        double fx = gx - ix;
        double fy = gy - iy;
        double south = heights[iy][ix] * (1.0 - fx) + heights[iy][ix + 1] * fx;
        double north = heights[iy + 1][ix] * (1.0 - fx) + heights[iy + 1][ix + 1] * fx;
        return south * (1.0 - fy) + north * fy;
    }

    public double latitude(double y) {
        if (!Double.isFinite(y)) {
            throw new IllegalArgumentException("y must be finite");
        }
        return centerLat + (y - (minY + 0.5 * (maxY - minY))) / metersPerDegreeLat;
    }

    public double longitude(double x) {
        if (!Double.isFinite(x)) {
            throw new IllegalArgumentException("x must be finite");
        }
        return centerLon + (x - (minX + 0.5 * (maxX - minX))) / metersPerDegreeLon;
    }

    private static void checkCoordinate(double value, double low, double high, String axis) {
        if (!Double.isFinite(value) || value < low - POSITION_TOLERANCE || value > high + POSITION_TOLERANCE) {
            throw new IllegalArgumentException(axis + "=" + value + " is outside DEM bounds [" + low + "," + high + "]");
        }
    }

    private static boolean finite(double... values) {
        for (double value : values) {
            if (!Double.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    private static IOException invalid(Path path, int line, String message) {
        return new IOException(path + ":" + line + ": " + message);
    }

    private static IOException invalid(Path path, int line, String message, Exception cause) {
        return new IOException(path + ":" + line + ": " + message, cause);
    }

    private static final class Node {
        final int ix, iy;
        final double x, y, lat, lon, height;

        Node(int ix, int iy, double x, double y, double lat, double lon, double height) {
            this.ix = ix;
            this.iy = iy;
            this.x = x;
            this.y = y;
            this.lat = lat;
            this.lon = lon;
            this.height = height;
        }
    }
}
