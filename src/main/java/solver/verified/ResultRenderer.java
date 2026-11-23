package solver.verified;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import javax.imageio.ImageIO;

/**
 * Dependency-free renderer for the verified solver's exported fields.
 *
 * <p>Usage: {@code java -Djava.awt.headless=true solver.verified.ResultRenderer RESULT_DIR}.
 * Input coordinates are metres, x east and y north. Streamlines are integrated
 * with midpoint RK2 through the sampled horizontal (u,v) field; they are not
 * particle paths or three-dimensional streamlines. No synthetic wind field is
 * generated here. Every plotted velocity comes from slice.csv.
 */
public final class ResultRenderer {
    private static final int WIDTH = 2100;
    private static final int HEIGHT = 1500;
    private static final Color PAPER = new Color(245, 248, 251);
    private static final Color INK = new Color(23, 46, 64);
    private static final Color MUTED = new Color(80, 101, 118);
    private static final Color RULE = new Color(210, 221, 229);
    private static final Color TEAL = new Color(0, 121, 137);
    private static final Color ORANGE = new Color(202, 104, 31);
    private static final Color[] SPEED_COLORS = {
        new Color(38, 33, 80), new Color(39, 73, 121), new Color(34, 122, 142),
        new Color(60, 170, 137), new Color(161, 204, 94), new Color(246, 222, 79)
    };
    private static final Color[] VERTICAL_COLORS = {
        new Color(32, 74, 134), new Color(78, 144, 188), new Color(170, 209, 221),
        new Color(249, 248, 241), new Color(244, 198, 148), new Color(210, 117, 76),
        new Color(153, 44, 53)
    };
    private static final Locale RU = Locale.forLanguageTag("ru-RU");

    private final Path directory;
    private final Properties metadata = new Properties();
    private final int nx;
    private final int ny;
    private final double[][] terrain;
    private final double[][] u;
    private final double[][] v;
    private final double[][] w;
    private final double[][] speed;
    private final double[][] agl;
    private final double[][] elevation;
    private final double[] xs;
    private final double[] ys;
    private final double dx;
    private final double dy;
    private final double xmin;
    private final double xmax;
    private final double ymin;
    private final double ymax;
    private final List<Map<String, Double>> diagnostics;

    private ResultRenderer(Path directory) throws IOException {
        this.directory = directory;
        try (Reader reader = Files.newBufferedReader(directory.resolve("metadata.properties"), StandardCharsets.UTF_8)) {
            metadata.load(reader);
        }
        nx = integer("nx");
        ny = integer("ny");
        if (nx < 2 || ny < 2) {
            throw new IOException("Rendering requires nx >= 2 and ny >= 2");
        }
        terrain = emptyField(); u = emptyField(); v = emptyField();
        w = emptyField(); speed = emptyField(); agl = emptyField(); elevation = emptyField();
        xs = new double[nx]; ys = new double[ny];
        Arrays.fill(xs, Double.NaN); Arrays.fill(ys, Double.NaN);
        for (Map<String, Double> row : readCsv(directory.resolve("terrain.csv"))) {
            int i = index(row, "ix", nx), j = index(row, "iy", ny);
            xs[i] = required(row, "x_m"); ys[j] = required(row, "y_m");
            terrain[i][j] = required(row, "elevation_m");
        }
        validateAxis(xs, "x_m"); validateAxis(ys, "y_m");
        dx = (xs[nx - 1] - xs[0]) / (nx - 1);
        dy = (ys[ny - 1] - ys[0]) / (ny - 1);
        xmin = xs[0] - 0.5 * dx; xmax = xs[nx - 1] + 0.5 * dx;
        ymin = ys[0] - 0.5 * dy; ymax = ys[ny - 1] + 0.5 * dy;
        for (Map<String, Double> row : readCsv(directory.resolve("slice.csv"))) {
            int i = index(row, "ix", nx), j = index(row, "iy", ny);
            u[i][j] = required(row, "u_mps"); v[i][j] = required(row, "v_mps");
            w[i][j] = required(row, "w_mps"); speed[i][j] = required(row, "speed_mps");
            agl[i][j] = required(row, "agl_m");
            elevation[i][j] = required(row, "z_m");
        }
        if (values(speed).length == 0 || values(w).length == 0) {
            throw new IOException("slice.csv contains no finite field values");
        }
        Path diagnosticFile = directory.resolve("diagnostics.csv");
        diagnostics = Files.isRegularFile(diagnosticFile) ? readCsv(diagnosticFile) : Collections.emptyList();
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("Usage: ResultRenderer RESULT_DIRECTORY");
        }
        System.setProperty("java.awt.headless", "true");
        ResultRenderer renderer = new ResultRenderer(Paths.get(args[0]).toAbsolutePath());
        renderer.renderMap(false, "wind-speed.png");
        renderer.renderMap(true, "vertical-wind.png");
        renderer.renderTerrain3d();
        if (!renderer.diagnostics.isEmpty()) {
            renderer.renderDiagnostics();
        }
    }

    private void renderMap(boolean vertical, String filename) throws IOException {
        BufferedImage image = canvas();
        Graphics2D g = graphics(image);
        header(g, vertical ? "Вертикальное движение воздуха" : "Ветер у Верхнего Услона",
            vertical ? "Срез над рельефом · положительная w направлена вверх"
                : "Скорость потока и интегрированные линии горизонтального движения");
        Rectangle2D.Double map = mapRectangle();
        double[] vals = values(vertical ? w : speed);
        double low = vertical ? -niceMaximum(Math.max(Math.abs(vals[0]), Math.abs(vals[vals.length - 1]))) : 0;
        double high = vertical ? -low : niceMaximum(vals[vals.length - 1]);
        drawRaster(g, map, vertical ? w : speed, low, high, vertical);
        Shape previousClip = g.getClip();
        g.clip(map);
        double contourStep = contourStep();
        drawContours(g, map, contourStep);
        drawStreamlines(g, map, vertical);
        g.setClip(previousClip);
        drawAxes(g, map);
        drawScale(g, map);
        sidebar(g, vertical, low, high, contourStep, vals);
        int foot = 1385;
        text(g, "Линии: интегрирование RK2 по (u, v) на данном срезе; не трёхмерные траектории частиц.", 130, foot, 23, MUTED, false);
        text(g, vertical ? "Цвет — вертикальная скорость w, м/с. Контуры и мягкое затенение показывают рельеф."
                : "Цвет — модуль скорости |V| = √(u² + v² + w²), м/с. Стрелки показывают движение воздуха.",
            130, foot + 36, 23, MUTED, false);
        footer(g);
        save(image, filename);
        g.dispose();
    }

    private Rectangle2D.Double mapRectangle() {
        double availableW = 1400, availableH = 1000;
        double scale = Math.min(availableW / (xmax - xmin), availableH / (ymax - ymin));
        double width = scale * (xmax - xmin), height = scale * (ymax - ymin);
        return new Rectangle2D.Double(130 + 0.5 * (availableW - width),
            265 + 0.5 * (availableH - height), width, height);
    }

    private void drawRaster(Graphics2D g, Rectangle2D.Double map, double[][] field,
                            double low, double high, boolean vertical) {
        int mw = (int) Math.ceil(map.width), mh = (int) Math.ceil(map.height);
        BufferedImage pixels = new BufferedImage(mw, mh, BufferedImage.TYPE_INT_RGB);
        for (int py = 0; py < mh; py++) {
            double y = ymax - (py + 0.5) / mh * (ymax - ymin);
            for (int px = 0; px < mw; px++) {
                double x = xmin + (px + 0.5) / mw * (xmax - xmin);
                double value = sample(field, x, y);
                if (!Double.isFinite(value)) {
                    pixels.setRGB(px, py, ((px / 10 + py / 10) % 2 == 0 ? new Color(226, 230, 233) : new Color(239, 241, 243)).getRGB());
                    continue;
                }
                Color base = palette((value - low) / (high - low), vertical);
                double slopeX = (sample(terrain, x + dx, y) - sample(terrain, x - dx, y)) / (2 * dx);
                double slopeY = (sample(terrain, x, y + dy) - sample(terrain, x, y - dy)) / (2 * dy);
                double light = (-0.48 * -slopeX + 0.58 * -slopeY + 0.66) / Math.sqrt(1 + slopeX * slopeX + slopeY * slopeY);
                double shade = Double.isFinite(light) ? clamp(0.88 + 0.17 * light, 0.77, 1.03) : 1;
                pixels.setRGB(px, py, shaded(base, shade).getRGB());
            }
        }
        g.drawImage(pixels, (int) map.x, (int) map.y, (int) map.width, (int) map.height, null);
    }

    private void drawContours(Graphics2D g, Rectangle2D.Double map, double step) {
        double[] heights = values(terrain);
        if (heights.length == 0 || heights[heights.length - 1] - heights[0] < 1e-8) return;
        g.setStroke(new BasicStroke(1.1f));
        g.setColor(new Color(23, 42, 43, 55));
        double first = Math.ceil(heights[0] / step) * step;
        for (double level = first; level <= heights[heights.length - 1]; level += step) {
            for (int i = 0; i < nx - 1; i++) {
                for (int j = 0; j < ny - 1; j++) {
                    double[] z = {terrain[i][j], terrain[i + 1][j], terrain[i + 1][j + 1], terrain[i][j + 1]};
                    if (!allFinite(z)) continue;
                    double[] cx = {xs[i], xs[i + 1], xs[i + 1], xs[i]};
                    double[] cy = {ys[j], ys[j], ys[j + 1], ys[j + 1]};
                    List<double[]> intersections = new ArrayList<>(4);
                    for (int edge = 0; edge < 4; edge++) {
                        int next = (edge + 1) % 4;
                        if ((z[edge] < level) != (z[next] < level)) {
                            double t = (level - z[edge]) / (z[next] - z[edge]);
                            intersections.add(new double[]{cx[edge] + t * (cx[next] - cx[edge]), cy[edge] + t * (cy[next] - cy[edge])});
                        }
                    }
                    for (int n = 0; n + 1 < intersections.size(); n += 2) {
                        double[] a = intersections.get(n), b = intersections.get(n + 1);
                        g.draw(new Line2D.Double(px(map, a[0]), py(map, a[1]), px(map, b[0]), py(map, b[1])));
                    }
                }
            }
        }
    }

    private void drawStreamlines(Graphics2D g, Rectangle2D.Double map, boolean vertical) {
        final int occupancyPx = 37;
        int ow = (int) map.width / occupancyPx + 2, oh = (int) map.height / occupancyPx + 2;
        boolean[][] occupied = new boolean[ow][oh];
        double integrationStep = 0.30 * Math.min(dx, dy);
        double seedDx = (xs[nx - 1] - xs[0]) / 21;
        double seedDy = (ys[ny - 1] - ys[0]) / 18;
        for (int sj = 0; sj < 19; sj++) {
            for (int si = 0; si < 22; si++) {
                double sx = xs[0] + (si + 0.30 * (sj % 2)) * seedDx;
                double sy = ys[0] + sj * seedDy;
                if (!inside(sx, sy) || occupied(occupied, map, sx, sy, occupancyPx)) continue;
                List<double[]> backwards = trace(sx, sy, -integrationStep);
                List<double[]> forwards = trace(sx, sy, integrationStep);
                Collections.reverse(backwards);
                List<double[]> points = new ArrayList<>(backwards.size() + forwards.size() + 1);
                points.addAll(backwards); points.add(new double[]{sx, sy}); points.addAll(forwards);
                if (points.size() < 5) continue;
                Path2D.Double path = new Path2D.Double();
                double distance = 0;
                List<double[]> arrows = new ArrayList<>();
                for (int k = 0; k < points.size(); k++) {
                    double x = px(map, points.get(k)[0]), y = py(map, points.get(k)[1]);
                    if (k == 0) path.moveTo(x, y); else {
                        double ax = px(map, points.get(k - 1)[0]), ay = py(map, points.get(k - 1)[1]);
                        path.lineTo(x, y);
                        distance += Math.hypot(x - ax, y - ay);
                        if (distance > 115) { arrows.add(new double[]{x, y, x - ax, y - ay}); distance = 0; }
                    }
                    int ox = (int) ((x - map.x) / occupancyPx), oy = (int) ((y - map.y) / occupancyPx);
                    if (ox >= 0 && ox < ow && oy >= 0 && oy < oh) occupied[ox][oy] = true;
                }
                g.setColor(vertical ? new Color(255, 255, 255, 175) : new Color(8, 31, 50, 130));
                g.setStroke(new BasicStroke(3.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(path);
                Color line = vertical ? new Color(22, 48, 65, 175) : new Color(255, 255, 250, 215);
                g.setColor(line);
                g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(path);
                for (double[] arrow : arrows) arrowHead(g, arrow[0], arrow[1], arrow[2], arrow[3], 9, line);
            }
        }
    }

    /** Fixed arc-length midpoint RK2; field magnitude controls only stopping. */
    private List<double[]> trace(double x, double y, double step) {
        List<double[]> points = new ArrayList<>();
        int limit = Math.min(20000, (int) (4 * Math.hypot(xmax - xmin, ymax - ymin) / Math.abs(step)) + 1);
        double startX = x, startY = y;
        for (int k = 0; k < limit; k++) {
            double ux = sample(u, x, y), vy = sample(v, x, y);
            double norm = Math.hypot(ux, vy);
            if (!Double.isFinite(norm) || norm < 1e-7) break;
            double mx = x + 0.5 * step * ux / norm, my = y + 0.5 * step * vy / norm;
            if (!inside(mx, my)) break;
            ux = sample(u, mx, my); vy = sample(v, mx, my); norm = Math.hypot(ux, vy);
            if (!Double.isFinite(norm) || norm < 1e-7) break;
            double nextX = x + step * ux / norm, nextY = y + step * vy / norm;
            if (!inside(nextX, nextY)) break;
            if (k > 25 && Math.hypot(nextX - startX, nextY - startY) < 1.5 * Math.abs(step)) break;
            points.add(new double[]{nextX, nextY}); x = nextX; y = nextY;
        }
        return points;
    }

    private boolean occupied(boolean[][] occupancy, Rectangle2D.Double map, double x, double y, int size) {
        int i = (int) ((px(map, x) - map.x) / size), j = (int) ((py(map, y) - map.y) / size);
        for (int a = Math.max(0, i - 1); a <= Math.min(occupancy.length - 1, i + 1); a++) {
            for (int b = Math.max(0, j - 1); b <= Math.min(occupancy[0].length - 1, j + 1); b++) {
                if (occupancy[a][b]) return true;
            }
        }
        return false;
    }

    private void drawAxes(Graphics2D g, Rectangle2D.Double map) {
        g.setStroke(new BasicStroke(1.7f)); g.setColor(new Color(91, 117, 132)); g.draw(map);
        double xstep = niceTick((xmax - xmin) / 5), ystep = niceTick((ymax - ymin) / 5);
        g.setFont(font(24, false));
        for (double x = Math.ceil(xmin / xstep) * xstep; x <= xmax; x += xstep) {
            double xx = px(map, x);
            g.setColor(RULE); g.draw(new Line2D.Double(xx, map.y + map.height, xx, map.y + map.height + 9));
            centered(g, format(x / 1000), (int) xx, (int) (map.y + map.height + 42), 24, MUTED, false);
        }
        for (double y = Math.ceil(ymin / ystep) * ystep; y <= ymax; y += ystep) {
            double yy = py(map, y);
            g.setColor(RULE); g.draw(new Line2D.Double(map.x - 9, yy, map.x, yy));
            right(g, format(y / 1000), (int) map.x - 17, (int) yy + 8, 24, MUTED);
        }
        centered(g, "Восток, км · локальная координата x", (int) (map.x + map.width / 2), (int) (map.y + map.height + 87), 25, INK, false);
        AffineTransform saved = g.getTransform();
        g.rotate(-Math.PI / 2, map.x - 92, map.y + map.height / 2);
        centered(g, "Север, км · локальная координата y", (int) map.x - 92, (int) (map.y + map.height / 2), 25, INK, false);
        g.setTransform(saved);
        g.setColor(new Color(255, 255, 255, 210));
        g.fillRoundRect((int) (map.x + map.width - 64), (int) map.y + 15, 51, 105, 11, 11);
        text(g, "С", (int) (map.x + map.width - 47), (int) map.y + 42, 25, INK, true);
        arrow(g, map.x + map.width - 39, map.y + 106, map.x + map.width - 39, map.y + 54, INK, 3.0f, 12);
    }

    private void drawScale(Graphics2D g, Rectangle2D.Double map) {
        double length = niceTick((xmax - xmin) / 6);
        double width = length / (xmax - xmin) * map.width;
        int x = (int) map.x + 24, y = (int) (map.y + map.height) - 35;
        g.setColor(new Color(255, 255, 255, 230));
        g.fillRoundRect(x - 13, y - 55, (int) width + 27, 75, 12, 12);
        centered(g, format(length / 1000) + " км", (int) (x + width / 2), y - 20, 22, INK, true);
        g.setColor(INK); g.setStroke(new BasicStroke(3));
        g.draw(new Line2D.Double(x, y, x + width, y));
        g.draw(new Line2D.Double(x, y - 7, x, y + 7));
        g.draw(new Line2D.Double(x + width, y - 7, x + width, y + 7));
    }

    private void sidebar(Graphics2D g, boolean vertical, double low, double high,
                         double contourStep, double[] vals) {
        int x = 1595, width = 380;
        text(g, vertical ? "ВЕРТИКАЛЬНАЯ СКОРОСТЬ" : "СКОРОСТЬ ПОТОКА", x, 273, 24, INK, true);
        text(g, vertical ? "w, м/с" : "|V|, м/с", x, 312, 27, INK, false);
        for (int i = 0; i < width; i++) {
            g.setColor(palette((double) i / (width - 1), vertical)); g.fillRect(x + i, 335, 1, 33);
        }
        for (int i = 0; i <= 4; i++) {
            int tx = x + i * width / 4;
            g.setColor(MUTED); g.drawLine(tx, 370, tx, 378);
            centered(g, format(low + i * (high - low) / 4), tx, 405, 22, MUTED, false);
        }
        if (vertical) text(g, "вниз               0               вверх", x, 445, 22, MUTED, false);
        line(g, x, 475, width);
        int y = 520;
        text(g, "УСЛОВНЫЙ СЦЕНАРИЙ", x, y, 23, TEAL, true);
        y += 43;
        y = wrapped(g, property("case_name", "Расчёт над рельефом"), x, y, width, 24, 31, INK, false, 2) + 21;
        text(g, "Входной ветер", x, y, 23, MUTED, false); y += 35;
        text(g, format(number("wind_speed_mps", Double.NaN)) + " м/с · от " + format(number("wind_from_deg", Double.NaN)) + "°", x, y, 29, INK, true); y += 39;
        text(g, cardinal(number("wind_from_deg", Double.NaN)) + " → " + cardinal(number("wind_to_deg", Double.NaN)), x, y, 25, INK, false); y += 58;
        text(g, "Время моделирования", x, y, 23, MUTED, false); y += 35;
        text(g, format(number("time_s", Double.NaN)) + " с", x, y, 29, INK, true); y += 56;
        text(g, "Высота среза над землёй", x, y, 23, MUTED, false); y += 35;
        double[] heights = values(agl);
        String height = format(number("slice_agl_m", Double.NaN)) + " м AGL";
        if (heights.length > 0 && heights[heights.length - 1] - heights[0] > Math.max(0.1, number("dz_m", 1) * 0.05)) {
            height = format(heights[0]) + "–" + format(heights[heights.length - 1]) + " м AGL";
        }
        text(g, height, x, y, 28, INK, true); y += 59;
        text(g, "Значения на срезе", x, y, 23, MUTED, false); y += 35;
        text(g, "min " + format(vals[0]) + " · max " + format(vals[vals.length - 1]), x, y, 25, INK, true); y += 36;
        text(g, "медиана " + format(quantile(vals, 0.5)) + " м/с", x, y, 24, INK, false); y += 54;
        text(g, "Сетка", x, y, 23, MUTED, false); y += 34;
        text(g, nx + " × " + ny + " × " + property("nz", "?"), x, y, 25, INK, true); y += 34;
        text(g, "Δx = " + format(dx) + " м; Δz = " + format(number("dz_m", Double.NaN)) + " м", x, y, 22, MUTED, false); y += 45;
        text(g, "Горизонтали через " + format(contourStep) + " м", x, y, 23, MUTED, false); y += 35;
        wrapped(g, "Рельеф: " + property("terrain_source", "terrain.csv"), x, y, width, 21, 28, MUTED, false, 4);
    }

    /** Orthographic terrain view. The same explicit vertical exaggeration is applied to w. */
    private void renderTerrain3d() throws IOException {
        BufferedImage image = canvas(); Graphics2D g = graphics(image);
        header(g, "Рельеф и движение воздуха", "Объёмный вид расчётного среза · ортографическая проекция");
        final double exaggeration = 8;
        double[] heights = values(terrain), speeds = values(speed);
        double bottom = heights[0] - 30;
        double high = niceMaximum(speeds[speeds.length - 1]);
        double vectorSeconds = 0.065 * Math.min(xmax - xmin, ymax - ymin) / Math.max(high, 1e-8);
        IsoProjection projection = new IsoProjection(exaggeration, bottom);
        for (int i = 0; i < nx; i++) for (int j = 0; j < ny; j++) {
            projection.include(xs[i], ys[j], terrain[i][j]);
            projection.include(xs[i], ys[j], bottom);
            projection.include(xs[i], ys[j], elevation[i][j]);
            projection.include(xs[i] + vectorSeconds * u[i][j], ys[j] + vectorSeconds * v[i][j], elevation[i][j] + vectorSeconds * w[i][j]);
        }
        projection.fit(130, 290, 1380, 950);
        Path2D.Double base = polygon(projection,
            new double[][]{{xs[0], ys[0], bottom}, {xs[nx - 1], ys[0], bottom},
                {xs[nx - 1], ys[ny - 1], bottom}, {xs[0], ys[ny - 1], bottom}});
        g.setColor(new Color(214, 224, 230)); g.fill(base);
        List<int[]> cells = new ArrayList<>();
        for (int i = 0; i < nx - 1; i++) for (int j = 0; j < ny - 1; j++) cells.add(new int[]{i, j});
        cells.sort((a, b) -> Double.compare(xs[b[0]] + ys[b[1]], xs[a[0]] + ys[a[1]]));
        for (int[] cell : cells) {
            int i = cell[0], j = cell[1];
            double z00 = terrain[i][j], z10 = terrain[i + 1][j], z11 = terrain[i + 1][j + 1], z01 = terrain[i][j + 1];
            if (!allFinite(new double[]{z00, z10, z11, z01})) continue;
            Path2D.Double face = polygon(projection, new double[][]{{xs[i], ys[j], z00},
                {xs[i + 1], ys[j], z10}, {xs[i + 1], ys[j + 1], z11}, {xs[i], ys[j + 1], z01}});
            double mean = 0.25 * (z00 + z10 + z11 + z01);
            double slopeX = (z10 + z11 - z00 - z01) / (2 * dx);
            double slopeY = (z01 + z11 - z00 - z10) / (2 * dy);
            double light = (0.5 * slopeX - 0.6 * slopeY + 0.7) / Math.sqrt(1 + slopeX * slopeX + slopeY * slopeY);
            double ratio = (mean - heights[0]) / Math.max(1, heights[heights.length - 1] - heights[0]);
            Color ground = blend(new Color(142, 183, 178), new Color(197, 185, 148), ratio);
            g.setColor(shaded(ground, clamp(0.76 + 0.28 * light, 0.65, 1.05))); g.fill(face);
            g.setColor(new Color(46, 76, 78, 35)); g.setStroke(new BasicStroke(0.7f)); g.draw(face);
        }
        // The visible front skirts expose the terrain's elevation, without inventing a water mask.
        for (int i = 0; i < nx - 1; i++) {
            Path2D.Double skirt = polygon(projection, new double[][]{{xs[i], ys[0], bottom},
                {xs[i + 1], ys[0], bottom}, {xs[i + 1], ys[0], terrain[i + 1][0]}, {xs[i], ys[0], terrain[i][0]}});
            g.setColor(new Color(169, 185, 187)); g.fill(skirt);
        }
        for (int j = 0; j < ny - 1; j++) {
            Path2D.Double skirt = polygon(projection, new double[][]{{xs[0], ys[j], bottom},
                {xs[0], ys[j + 1], bottom}, {xs[0], ys[j + 1], terrain[0][j + 1]}, {xs[0], ys[j], terrain[0][j]}});
            g.setColor(new Color(149, 168, 175)); g.fill(skirt);
        }
        int strideX = Math.max(1, (int) Math.ceil(nx / 8.0));
        int strideY = Math.max(1, (int) Math.ceil(ny / 8.0));
        for (int j = ny - 1 - strideY / 2; j >= strideY / 2; j -= strideY) {
            for (int i = nx - 1 - strideX / 2; i >= strideX / 2; i -= strideX) {
                double z = elevation[i][j], uu = u[i][j], vv = v[i][j], ww = w[i][j];
                if (!allFinite(new double[]{z, uu, vv, ww, speed[i][j]})) continue;
                double[] start = projection.point(xs[i], ys[j], z);
                double[] end = projection.point(xs[i] + vectorSeconds * uu, ys[j] + vectorSeconds * vv, z + vectorSeconds * ww);
                double[] ground = projection.point(xs[i], ys[j], terrain[i][j]);
                g.setColor(new Color(40, 68, 86, 65));
                g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, new float[]{3, 5}, 0));
                g.draw(new Line2D.Double(ground[0], ground[1], start[0], start[1]));
                g.fillOval((int) ground[0] - 2, (int) ground[1] - 2, 4, 4);
                arrow(g, start[0], start[1], end[0], end[1], new Color(28, 49, 67, 180), 5.8f, 12);
                arrow(g, start[0], start[1], end[0], end[1], palette(speed[i][j] / high, false), 3.3f, 9);
            }
        }
        // Local coordinate triad is separate from the model; its directions use the same projection.
        int ax = 280, ay = 1260;
        double axisSize = 100;
        arrow(g, ax, ay, ax + axisSize * IsoProjection.HORIZONTAL, ay - axisSize * IsoProjection.PLANAR_VERTICAL, INK, 3, 12);
        arrow(g, ax, ay, ax - axisSize * IsoProjection.HORIZONTAL, ay - axisSize * IsoProjection.PLANAR_VERTICAL, INK, 3, 12);
        arrow(g, ax, ay, ax, ay - 105, INK, 3, 12);
        text(g, "Восток", ax + 91, ay - 24, 23, INK, false);
        right(g, "Север", ax - 93, ay - 24, 23, INK);
        text(g, "z", ax + 12, ay - 106, 24, INK, true);
        int sideX = 1595, width = 380;
        text(g, "ЦВЕТ СТРЕЛОК", sideX, 273, 24, INK, true);
        text(g, "|V|, м/с", sideX, 312, 27, INK, false);
        for (int i = 0; i < width; i++) { g.setColor(palette((double) i / (width - 1), false)); g.fillRect(sideX + i, 335, 1, 33); }
        for (int i = 0; i <= 4; i++) centered(g, format(high * i / 4), sideX + i * width / 4, 405, 22, MUTED, false);
        line(g, sideX, 445, width);
        text(g, "УСЛОВНЫЙ СЦЕНАРИЙ", sideX, 490, 23, TEAL, true);
        text(g, format(number("wind_speed_mps", Double.NaN)) + " м/с · от " + format(number("wind_from_deg", Double.NaN)) + "°", sideX, 535, 29, INK, true);
        text(g, cardinal(number("wind_from_deg", Double.NaN)) + " → " + cardinal(number("wind_to_deg", Double.NaN)), sideX, 574, 25, INK, false);
        text(g, "Срез: " + format(number("slice_agl_m", Double.NaN)) + " м над землёй", sideX, 639, 26, INK, true);
        text(g, "Время: " + format(number("time_s", Double.NaN)) + " с", sideX, 678, 26, INK, true);
        text(g, "Рельеф", sideX, 748, 23, MUTED, false);
        text(g, format(heights[0]) + "–" + format(heights[heights.length - 1]) + " м", sideX, 785, 29, INK, true);
        text(g, "вертикальное увеличение ×8", sideX, 824, 24, INK, false);
        text(g, "Область", sideX, 890, 23, MUTED, false);
        text(g, format((xmax - xmin) / 1000) + " × " + format((ymax - ymin) / 1000) + " км", sideX, 928, 28, INK, true);
        wrapped(g, "Стрелки показывают (u, v, w). Их горизонтальная длина пропорциональна горизонтальной скорости; вертикальная составляющая увеличена вместе с рельефом.",
            sideX, 1005, width, 23, 32, MUTED, false, 6);
        text(g, "Стрелки расположены на расчётном AGL-срезе. Пунктир связывает точки с землёй.", 130, 1385, 23, MUTED, false);
        text(g, "Вертикальный масштаб рельефа и стрелок увеличен ×8; цвета скорости сохраняют реальные единицы.", 130, 1421, 23, MUTED, false);
        footer(g); save(image, "terrain-wind-3d.png"); g.dispose();
    }

    private static Color blend(Color a, Color b, double ratio) {
        double t = clamp(ratio, 0, 1);
        return new Color((int) (a.getRed() * (1 - t) + b.getRed() * t),
            (int) (a.getGreen() * (1 - t) + b.getGreen() * t), (int) (a.getBlue() * (1 - t) + b.getBlue() * t));
    }

    private static Path2D.Double polygon(IsoProjection projection, double[][] vertices) {
        Path2D.Double path = new Path2D.Double();
        for (int k = 0; k < vertices.length; k++) {
            double[] point = projection.point(vertices[k][0], vertices[k][1], vertices[k][2]);
            if (k == 0) path.moveTo(point[0], point[1]); else path.lineTo(point[0], point[1]);
        }
        path.closePath(); return path;
    }

    private static final class IsoProjection {
        // Azimuth 225 degrees, elevation 30 degrees: orthonormal screen axes.
        private static final double HORIZONTAL = Math.sqrt(0.5);
        private static final double PLANAR_VERTICAL = 0.5 * HORIZONTAL;
        private static final double Z_VERTICAL = Math.sqrt(3) / 2;
        private final double exaggeration;
        private final double originZ;
        private double lowX = Double.POSITIVE_INFINITY, highX = Double.NEGATIVE_INFINITY;
        private double lowY = Double.POSITIVE_INFINITY, highY = Double.NEGATIVE_INFINITY;
        private double scale = 1, offsetX, offsetY;
        IsoProjection(double exaggeration, double originZ) { this.exaggeration = exaggeration; this.originZ = originZ; }
        void include(double x, double y, double z) {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return;
            double sx = HORIZONTAL * (x - y), sy = -PLANAR_VERTICAL * (x + y) - Z_VERTICAL * exaggeration * (z - originZ);
            lowX = Math.min(lowX, sx); highX = Math.max(highX, sx); lowY = Math.min(lowY, sy); highY = Math.max(highY, sy);
        }
        void fit(double x, double y, double width, double height) {
            scale = Math.min(width / Math.max(1, highX - lowX), height / Math.max(1, highY - lowY));
            offsetX = x + 0.5 * (width - scale * (highX - lowX)) - scale * lowX;
            offsetY = y + 0.5 * (height - scale * (highY - lowY)) - scale * lowY;
        }
        double[] point(double x, double y, double z) {
            return new double[]{offsetX + scale * HORIZONTAL * (x - y), offsetY + scale * (-PLANAR_VERTICAL * (x + y) - Z_VERTICAL * exaggeration * (z - originZ))};
        }
    }

    private void renderDiagnostics() throws IOException {
        BufferedImage image = canvas(); Graphics2D g = graphics(image);
        header(g, "Как прошёл расчёт", "Контроль численного решения · данные из diagnostics.csv");
        int left = 130, top = 255, gapX = 110, gapY = 38, pw = 865, ph = 335;
        chart(g, left, top, pw, ph, "Совмещённое число Куранта", "CFL", false,
            new String[]{"cfl"}, new String[]{"CFL"}, new Color[]{TEAL});
        chart(g, left + pw + gapX, top, pw, ph, "Максимальная скорость", "м/с", false,
            new String[]{"max_speed_mps"}, new String[]{"max |V|"}, new Color[]{ORANGE});
        chart(g, left, top + ph + gapY, pw, ph, "Невязка несжимаемости", "с⁻¹ · log₁₀", true,
            new String[]{"div_rms_s1", "div_max_s1"}, new String[]{"RMS div", "max |div|"}, new Color[]{TEAL, ORANGE});
        chart(g, left + pw + gapX, top + ph + gapY, pw, ph, "Невязка уравнения Пуассона", "относительная · log₁₀", true,
            new String[]{"poisson_rel_residual"}, new String[]{"невязка"}, new Color[]{new Color(100, 81, 153)});
        chart(g, left, top + 2 * (ph + gapY), pw, ph, "Обновление после задания границ", "относительная норма; шаги ≥ 1 · log₁₀", true,
            new String[]{"relative_change"}, new String[]{"обновление"}, new Color[]{TEAL});
        chart(g, left + pw + gapX, top + 2 * (ph + gapY), pw, ph, "Небаланс потока массы", "доля · log₁₀", true,
            new String[]{"mass_imbalance_fraction"}, new String[]{"небаланс"}, new Color[]{ORANGE});
        text(g, "Норма обновления включает повторное задание выходных условий; стационарность не подтверждена.", 130, 1372, 23, MUTED, false);
        text(g, "На логарифмических шкалах нулевые значения показаны на уровне 10⁻¹⁶.", 130, 1405, 23, MUTED, false);
        footer(g); save(image, "solver-diagnostics.png"); g.dispose();
    }

    private void chart(Graphics2D g, int x, int y, int width, int height, String title, String unit,
                       boolean log, String[] keys, String[] labels, Color[] colors) {
        g.setColor(Color.WHITE); g.fillRoundRect(x - 25, y - 36, width + 50, height + 10, 22, 22);
        text(g, title, x, y, 27, INK, true);
        text(g, unit, x, y + 31, 21, MUTED, false);
        Rectangle2D.Double plot = new Rectangle2D.Double(x + 112, y + 56, width - 142, height - 133);
        double tmin = Double.POSITIVE_INFINITY, tmax = Double.NEGATIVE_INFINITY;
        double yminV = Double.POSITIVE_INFINITY, ymaxV = Double.NEGATIVE_INFINITY;
        for (Map<String, Double> row : diagnostics) {
            double time = row.getOrDefault("time_s", Double.NaN);
            if (!Double.isFinite(time)) continue;
            tmin = Math.min(tmin, time); tmax = Math.max(tmax, time);
            for (String key : keys) {
                double value = diagnosticValue(row, key, log);
                if (Double.isFinite(value)) { yminV = Math.min(yminV, value); ymaxV = Math.max(ymaxV, value); }
            }
        }
        if (!Double.isFinite(yminV) || !Double.isFinite(tmin)) {
            text(g, "Нет конечных значений", x + 120, y + 145, 25, MUTED, false); return;
        }
        if (tmax <= tmin) tmax = tmin + 1;
        if (log) { yminV = Math.floor(yminV); ymaxV = Math.ceil(ymaxV); }
        else { yminV = Math.min(0, yminV); ymaxV = Math.max(ymaxV * 1.07, ymaxV + 1e-12); }
        if (ymaxV - yminV < 1e-12) ymaxV = yminV + 1;
        for (int i = 0; i <= 4; i++) {
            double yy = plot.y + i * plot.height / 4;
            g.setColor(RULE); g.setStroke(new BasicStroke(1)); g.draw(new Line2D.Double(plot.x, yy, plot.x + plot.width, yy));
            double value = ymaxV - i * (ymaxV - yminV) / 4;
            String label = log ? "10^" + format(value) : scientific(value);
            right(g, label, (int) plot.x - 14, (int) yy + 7, 20, MUTED);
            double xx = plot.x + i * plot.width / 4;
            centered(g, format(tmin + i * (tmax - tmin) / 4), (int) xx, (int) (plot.y + plot.height + 30), 20, MUTED, false);
        }
        g.setColor(RULE); g.draw(plot);
        Shape saved = g.getClip(); g.clip(plot);
        for (int s = 0; s < keys.length; s++) {
            Path2D.Double line = new Path2D.Double(); boolean connected = false;
            int count = 0; double lastX = 0, lastY = 0;
            for (Map<String, Double> row : diagnostics) {
                double time = row.getOrDefault("time_s", Double.NaN), value = diagnosticValue(row, keys[s], log);
                if (!Double.isFinite(time) || !Double.isFinite(value)) { connected = false; continue; }
                double xx = plot.x + (time - tmin) / (tmax - tmin) * plot.width;
                double yy = plot.y + (ymaxV - value) / (ymaxV - yminV) * plot.height;
                if (connected) line.lineTo(xx, yy); else line.moveTo(xx, yy);
                connected = true; count++; lastX = xx; lastY = yy;
            }
            g.setColor(colors[s]); g.setStroke(new BasicStroke(2.5f)); g.draw(line);
            if (count == 1) g.fillOval((int) lastX - 4, (int) lastY - 4, 8, 8);
        }
        g.setClip(saved);
        int legendX = (int) plot.x;
        for (int s = 0; s < keys.length; s++) {
            g.setColor(colors[s]); g.setStroke(new BasicStroke(3)); g.drawLine(legendX, y + height - 23, legendX + 26, y + height - 23);
            text(g, labels[s], legendX + 36, y + height - 16, 20, MUTED, false);
            legendX += 200;
        }
        right(g, "время, с", (int) (plot.x + plot.width), y + height - 16, 20, MUTED);
    }

    private static double transform(double value, boolean log) {
        if (!Double.isFinite(value)) return Double.NaN;
        if (!log) return value;
        // A zero residual is shown at the numerical display floor, never discarded.
        return value < 0 ? Double.NaN : Math.log10(Math.max(value, 1e-16));
    }

    private static double diagnosticValue(Map<String, Double> row, String key, boolean log) {
        // The initial row has no preceding update; its placeholder zero is not a measurement.
        if ("relative_change".equals(key) && row.getOrDefault("step", 0.0) <= 0) return Double.NaN;
        return transform(row.getOrDefault(key, Double.NaN), log);
    }

    private void header(Graphics2D g, String title, String subtitle) {
        text(g, "ВЕРХНИЙ УСЛОН  /  ЧИСЛЕННАЯ МОДЕЛЬ", 130, 76, 24, TEAL, true);
        text(g, title, 130, 144, 52, INK, true);
        text(g, subtitle, 130, 190, 27, MUTED, false);
        String scenario = format(number("wind_speed_mps", Double.NaN)) + " м/с · от " + format(number("wind_from_deg", Double.NaN))
            + "° · t = " + format(number("time_s", Double.NaN)) + " с";
        right(g, scenario, 1975, 76, 24, INK);
        line(g, 130, 221, 1845);
    }

    private void footer(Graphics2D g) {
        line(g, 130, 1450, 1845);
        text(g, "Условный сценарий · не прогноз погоды", 130, 1482, 22, MUTED, false);
        right(g, "Центр области: " + formatCoordinate(number("center_lat", Double.NaN)) + "° с. ш., "
            + formatCoordinate(number("center_lon", Double.NaN)) + "° в. д.", 1975, 1482, 22, MUTED);
    }

    private BufferedImage canvas() {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics(); g.setColor(PAPER); g.fillRect(0, 0, WIDTH, HEIGHT); g.dispose();
        return image;
    }

    private static Graphics2D graphics(BufferedImage image) {
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        return g;
    }

    private void save(BufferedImage image, String filename) throws IOException {
        Path target = directory.resolve(filename);
        if (!ImageIO.write(image, "png", target.toFile())) throw new IOException("No PNG writer available");
        System.out.println(target);
    }

    private double sample(double[][] field, double x, double y) {
        double gx = clamp((x - xs[0]) / dx, 0, nx - 1), gy = clamp((y - ys[0]) / dy, 0, ny - 1);
        int i = Math.min(nx - 2, (int) Math.floor(gx)), j = Math.min(ny - 2, (int) Math.floor(gy));
        double tx = gx - i, ty = gy - j;
        double a = field[i][j], b = field[i + 1][j], c = field[i][j + 1], d = field[i + 1][j + 1];
        if (!Double.isFinite(a) || !Double.isFinite(b) || !Double.isFinite(c) || !Double.isFinite(d)) return Double.NaN;
        return (1 - ty) * ((1 - tx) * a + tx * b) + ty * ((1 - tx) * c + tx * d);
    }

    private boolean inside(double x, double y) { return x >= xs[0] && x <= xs[nx - 1] && y >= ys[0] && y <= ys[ny - 1]; }
    private double px(Rectangle2D.Double map, double x) { return map.x + (x - xmin) / (xmax - xmin) * map.width; }
    private double py(Rectangle2D.Double map, double y) { return map.y + (ymax - y) / (ymax - ymin) * map.height; }

    private double contourStep() {
        double[] values = values(terrain);
        return values.length == 0 ? 20 : Math.max(5, niceTick((values[values.length - 1] - values[0]) / 12));
    }

    private static Color palette(double t, boolean vertical) {
        Color[] colors = vertical ? VERTICAL_COLORS : SPEED_COLORS;
        double position = clamp(t, 0, 1) * (colors.length - 1);
        int i = Math.min(colors.length - 2, (int) position); double fraction = position - i;
        Color a = colors[i], b = colors[i + 1];
        return new Color((int) Math.round(a.getRed() + fraction * (b.getRed() - a.getRed())),
            (int) Math.round(a.getGreen() + fraction * (b.getGreen() - a.getGreen())),
            (int) Math.round(a.getBlue() + fraction * (b.getBlue() - a.getBlue())));
    }

    private static Color shaded(Color color, double shade) {
        return new Color((int) clamp(color.getRed() * shade, 0, 255),
            (int) clamp(color.getGreen() * shade, 0, 255), (int) clamp(color.getBlue() * shade, 0, 255));
    }

    private static void arrow(Graphics2D g, double x1, double y1, double x2, double y2, Color color, float stroke, double size) {
        g.setColor(color); g.setStroke(new BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Double(x1, y1, x2, y2)); arrowHead(g, x2, y2, x2 - x1, y2 - y1, size, color);
    }

    private static void arrowHead(Graphics2D g, double x, double y, double vx, double vy, double size, Color color) {
        double norm = Math.hypot(vx, vy); if (norm < 1e-10) return;
        vx /= norm; vy /= norm;
        Path2D.Double path = new Path2D.Double(); path.moveTo(x, y);
        path.lineTo(x - size * vx + 0.45 * size * vy, y - size * vy - 0.45 * size * vx);
        path.lineTo(x - size * vx - 0.45 * size * vy, y - size * vy + 0.45 * size * vx); path.closePath();
        g.setColor(color); g.fill(path);
    }

    private static Font font(int size, boolean bold) { return new Font("DejaVu Sans", bold ? Font.BOLD : Font.PLAIN, size); }
    private static void text(Graphics2D g, String value, int x, int y, int size, Color color, boolean bold) {
        g.setFont(font(size, bold)); g.setColor(color); g.drawString(value, x, y);
    }
    private static void centered(Graphics2D g, String value, int x, int y, int size, Color color, boolean bold) {
        g.setFont(font(size, bold)); text(g, value, x - g.getFontMetrics().stringWidth(value) / 2, y, size, color, bold);
    }
    private static void right(Graphics2D g, String value, int x, int y, int size, Color color) {
        g.setFont(font(size, false)); text(g, value, x - g.getFontMetrics().stringWidth(value), y, size, color, false);
    }
    private static int wrapped(Graphics2D g, String value, int x, int y, int width, int size, int lineHeight, Color color, boolean bold, int maxLines) {
        g.setFont(font(size, bold)); FontMetrics metrics = g.getFontMetrics(); String line = "";
        List<String> lines = new ArrayList<>();
        for (String word : value.split("\\s+")) {
            if (!line.isEmpty() && metrics.stringWidth(line + " " + word) > width) {
                lines.add(line); line = word;
            } else line = line.isEmpty() ? word : line + " " + word;
            while (metrics.stringWidth(line) > width) {
                int split = line.length() - 1;
                while (split > 1 && metrics.stringWidth(line.substring(0, split)) > width) split--;
                lines.add(line.substring(0, split)); line = line.substring(split);
            }
        }
        if (!line.isEmpty()) lines.add(line);
        for (int i = 0; i < Math.min(maxLines, lines.size()); i++) {
            line = lines.get(i);
            if (i == maxLines - 1 && lines.size() > maxLines) {
                while (!line.isEmpty() && metrics.stringWidth(line + "…") > width) line = line.substring(0, line.length() - 1);
                line += "…";
            }
            text(g, line, x, y, size, color, bold); y += lineHeight;
        }
        return y;
    }
    private static void line(Graphics2D g, int x, int y, int width) { g.setColor(RULE); g.setStroke(new BasicStroke(1.5f)); g.drawLine(x, y, x + width, y); }

    private double[][] emptyField() { double[][] result = new double[nx][ny]; for (double[] column : result) Arrays.fill(column, Double.NaN); return result; }
    private int integer(String key) throws IOException {
        try { return Integer.parseInt(metadata.getProperty(key)); } catch (RuntimeException error) { throw new IOException("Missing or invalid metadata key: " + key, error); }
    }
    private String property(String key, String fallback) { return metadata.getProperty(key, fallback); }
    private double number(String key, double fallback) {
        try { return Double.parseDouble(metadata.getProperty(key)); } catch (RuntimeException error) { return fallback; }
    }
    private static double[] values(double[][] field) {
        double[] tmp = new double[field.length * field[0].length]; int n = 0;
        for (double[] column : field) for (double value : column) if (Double.isFinite(value)) tmp[n++] = value;
        double[] result = Arrays.copyOf(tmp, n); Arrays.sort(result); return result;
    }
    private static double quantile(double[] sorted, double q) {
        double pos = q * (sorted.length - 1); int a = (int) pos, b = Math.min(sorted.length - 1, a + 1);
        return sorted[a] + (pos - a) * (sorted[b] - sorted[a]);
    }
    private static boolean allFinite(double[] values) { for (double value : values) if (!Double.isFinite(value)) return false; return true; }
    private static double clamp(double value, double low, double high) { return Math.max(low, Math.min(high, value)); }
    private static double niceMaximum(double value) {
        if (!(value > 0)) return 1;
        double step = Math.pow(10, Math.floor(Math.log10(value)) - 1);
        return Math.ceil(value / step) * step;
    }
    private static double niceTick(double value) {
        if (!(value > 0)) return 1;
        double power = Math.pow(10, Math.floor(Math.log10(value))), n = value / power;
        return (n >= 5 ? 5 : n >= 2 ? 2 : 1) * power;
    }
    private static String format(double value) {
        if (!Double.isFinite(value)) return "—";
        double abs = Math.abs(value); int decimals = abs >= 100 ? 0 : abs >= 10 ? 1 : abs >= 1 ? 2 : 3;
        String result = String.format(RU, "%." + decimals + "f", value);
        if (result.indexOf(',') >= 0) result = result.replaceAll("0+$", "").replaceAll(",$", "");
        return result.equals("-0") ? "0" : result;
    }
    private static String scientific(double value) {
        if (value != 0 && (Math.abs(value) >= 1e5 || Math.abs(value) < 1e-3)) return String.format(RU, "%.1e", value);
        return format(value);
    }
    private static String formatCoordinate(double value) { return Double.isFinite(value) ? String.format(RU, "%.4f", value) : "—"; }
    private static String cardinal(double degrees) {
        if (!Double.isFinite(degrees)) return "—";
        String[] points = {"С", "СВ", "В", "ЮВ", "Ю", "ЮЗ", "З", "СЗ"};
        return points[(int) Math.floor((((degrees % 360) + 360) % 360 + 22.5) / 45) % 8];
    }
    private static int index(Map<String, Double> row, String key, int bound) throws IOException {
        double value = required(row, key); int result = (int) value;
        if (value != result || result < 0 || result >= bound) throw new IOException("Out-of-range index " + key + "=" + value);
        return result;
    }
    private static double required(Map<String, Double> row, String key) throws IOException {
        if (!row.containsKey(key)) throw new IOException("Missing CSV column: " + key);
        return row.get(key);
    }
    private static void validateAxis(double[] axis, String name) throws IOException {
        double step = (axis[axis.length - 1] - axis[0]) / (axis.length - 1);
        if (!Double.isFinite(step) || step <= 0) throw new IOException("Invalid axis " + name);
        for (int i = 0; i < axis.length; i++) {
            if (!Double.isFinite(axis[i]) || Math.abs(axis[i] - axis[0] - i * step) > 1e-5 * Math.max(1, step)) {
                throw new IOException("Incomplete or non-uniform axis " + name + " at " + i);
            }
        }
    }
    private static List<Map<String, Double>> readCsv(Path file) throws IOException {
        List<Map<String, Double>> rows = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String header = reader.readLine(); if (header == null) throw new IOException("Empty CSV: " + file);
            String[] names = header.replace("\uFEFF", "").trim().split(",", -1);
            for (int i = 0; i < names.length; i++) names[i] = names[i].trim();
            String line; int lineNumber = 1;
            while ((line = reader.readLine()) != null) {
                lineNumber++; if (line.trim().isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.trim().split(",", -1);
                if (parts.length != names.length) throw new IOException("Wrong column count in " + file + " line " + lineNumber);
                Map<String, Double> row = new HashMap<>();
                try {
                    for (int i = 0; i < names.length; i++) row.put(names[i], parts[i].trim().isEmpty() ? Double.NaN : Double.parseDouble(parts[i].trim()));
                } catch (NumberFormatException error) { throw new IOException("Non-numeric CSV value in " + file + " line " + lineNumber, error); }
                rows.add(row);
            }
        }
        return rows;
    }
}
