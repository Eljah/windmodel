package solver.verified;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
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
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import javax.imageio.ImageIO;

/**
 * Java2D atlas of independent wind solutions at a fixed mast elevation over water.
 *
 * <p>Usage: {@code MastAtlasRenderer RESULT_ROOT [OUTPUT_DIR] [--preview=000]}.
 * The normal run requires all d000..d345 directories in 15-degree increments.
 * Preview renders just one already completed solution. Every case must contain
 * mast-water.csv; no AGL or rotated-field fallback is used. The source water_mask
 * is authoritative. Arrows use source-cell u,v, never a rotated reference field.
 */
public final class MastAtlasRenderer {
    private static final int W = 1800;
    private static final int H = 1600;
    private static final double COLOR_MAX = 12;
    private static final double ARROW_LENGTH_PIXELS = 40;
    private static final double CALM_THRESHOLD_MPS = 0.2;
    private static final Locale RU = Locale.forLanguageTag("ru-RU");
    private static final Color BACKGROUND = new Color(246, 249, 251);
    private static final Color INK = new Color(24, 48, 66);
    private static final Color MUTED = new Color(82, 104, 119);
    private static final Color TEAL = new Color(0, 111, 128);
    private static final Color[] WATER_PALETTE = {
        new Color(36, 39, 94), new Color(33, 91, 146), new Color(36, 145, 163),
        new Color(80, 185, 153), new Color(171, 212, 106), new Color(247, 224, 89)
    };

    private MastAtlasRenderer() { }

    public static void main(String[] args) throws IOException {
        if (args.length < 1 || args.length > 3) {
            throw new IllegalArgumentException("Usage: MastAtlasRenderer RESULT_ROOT [OUTPUT_DIR] [--preview=000]");
        }
        System.setProperty("java.awt.headless", "true");
        Path root = Paths.get(args[0]).toAbsolutePath();
        Path output = root.resolve("atlas");
        Integer preview = null;
        boolean outputSeen = false;
        for (int i = 1; i < args.length; i++) {
            if (args[i].startsWith("--preview=")) {
                preview = Integer.parseInt(args[i].substring("--preview=".length()));
                if (preview < 0 || preview > 345 || preview % 15 != 0) {
                    throw new IllegalArgumentException("Preview direction must be 0..345, in 15 degree increments");
                }
            } else if (!outputSeen) {
                output = Paths.get(args[i]).toAbsolutePath(); outputSeen = true;
            } else throw new IllegalArgumentException("Unknown argument: " + args[i]);
        }
        List<Case> cases = new ArrayList<>();
        if (preview != null) {
            cases.add(new Case(root.resolve(String.format(Locale.ROOT, "d%03d", preview)), preview));
        } else {
            // Validate the entire atlas before writing any deliverable.
            for (int direction = 0; direction < 360; direction += 15) {
                Case data = new Case(root.resolve(String.format(Locale.ROOT, "d%03d", direction)), direction);
                if (!cases.isEmpty()) data.requireComparable(cases.get(0));
                cases.add(data);
            }
        }
        Files.createDirectories(output);
        for (Case data : cases) {
            Path file = output.resolve(String.format(Locale.ROOT, "wind-from-%03d.png", data.direction));
            write(render(data), file);
        }
        if (preview == null) {
            for (int group = 0; group < 6; group++) {
                int start = group * 60, end = start + 45;
                renderSheet(output, cases.subList(group * 4, group * 4 + 4),
                    2, 2, 2400, 2200, String.format(Locale.ROOT, "directions-%03d-%03d.png", start, end), false);
            }
            renderSheet(output, cases, 6, 4, 3600, 2220, "all-24-directions.png", true);
        }
    }

    private static BufferedImage render(Case data) {
        BufferedImage result = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = graphics(result); g.setColor(BACKGROUND); g.fillRect(0, 0, W, H);
        text(g, "ВЕРХНИЙ УСЛОН  /  ВЕТЕР НА ВЫСОТЕ МАЧТЫ", 100, 60, 25, TEAL, true);
        text(g, String.format(Locale.ROOT, "Ветер ОТ %03d°", data.direction) + (data.direction % 90 == 0 ? " *" : ""), 100, 126, 49, INK, true);
        right(g, String.format(Locale.ROOT, "внешний поток К %03d°", (data.direction + 180) % 360), 1700, 124, 30, INK);
        text(g, fmt(data.mastHeight) + " м над водой  ·  " + fmt(data.inletSpeed)
            + " м/с на границе  ·  " + fmt(data.time / 60) + " мин  ·  приближённый сценарий", 100, 177, 28, MUTED, false);
        g.setColor(new Color(210, 221, 229)); g.setStroke(new BasicStroke(1.5f)); g.drawLine(100, 200, 1700, 200);
        Rectangle2D.Double map = mapRectangle(data);
        Raster raster = drawRaster(data, map);
        g.drawImage(raster.image, (int) map.x, (int) map.y, (int) map.width, (int) map.height, null);
        Shape savedClip = g.getClip(); g.clip(map);
        drawContours(g, data, map);
        drawShore(g, data, map);
        g.setClip(savedClip);
        drawArrows(g, data, map, raster);
        drawInteriorBoundary(g, data, map);
        drawAxes(g, data, map);
        drawCompass(g, map);
        drawScale(g, data, map);
        drawLegend(g, data);
        g.dispose(); return result;
    }

    private static Rectangle2D.Double mapRectangle(Case data) {
        double factor = Math.min(1440 / (data.xmax - data.xmin), 1100 / (data.ymax - data.ymin));
        double width = factor * (data.xmax - data.xmin), height = factor * (data.ymax - data.ymin);
        return new Rectangle2D.Double(180 + (1440 - width) / 2, 225 + (1100 - height) / 2, width, height);
    }

    private static Raster drawRaster(Case data, Rectangle2D.Double map) {
        int width = (int) Math.round(map.width), height = (int) Math.round(map.height);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        boolean[][] mask = new boolean[width][height];
        double reliefRange = Math.max(1, data.maxTerrain - data.minTerrain);
        for (int py = 0; py < height; py++) {
            double y = data.ymax - (py + .5) / height * (data.ymax - data.ymin);
            int j = data.cellY(y);
            for (int px = 0; px < width; px++) {
                double x = data.xmin + (px + .5) / width * (data.xmax - data.xmin);
                int i = data.cellX(x);
                boolean water = data.water[i][j]; mask[px][py] = water;
                Color color;
                if (water) {
                    double[] horizontal = data.sampleWaterVelocity(x, y);
                    color = palette(Math.hypot(horizontal[0], horizontal[1]) / COLOR_MAX);
                } else {
                    double terrain = data.sampleTerrain(x, y);
                    double shadeX = (data.sampleTerrain(x + data.dx, y) - data.sampleTerrain(x - data.dx, y)) / (2 * data.dx);
                    double shadeY = (data.sampleTerrain(x, y + data.dy) - data.sampleTerrain(x, y - data.dy)) / (2 * data.dy);
                    double light = (.5 * shadeX - .5 * shadeY + .7) / Math.sqrt(1 + shadeX * shadeX + shadeY * shadeY);
                    double grey = 234 - 35 * (terrain - data.minTerrain) / reliefRange + 24 * (light - .7);
                    int value = (int) clamp(grey, 155, 242);
                    color = new Color(value, value + 1, Math.min(255, value + 3));
                }
                image.setRGB(px, py, color.getRGB());
            }
        }
        return new Raster(image, mask);
    }

    private static void drawContours(Graphics2D g, Case data, Rectangle2D.Double map) {
        g.setColor(new Color(73, 83, 87, 66)); g.setStroke(new BasicStroke(1.1f));
        double step = Math.max(10, niceStep((data.maxTerrain - data.minTerrain) / 12));
        for (double level = Math.ceil(Math.max(data.waterLevel + .5, data.minTerrain) / step) * step;
             level <= data.maxTerrain; level += step) {
            for (int i = 0; i < data.nx - 1; i++) for (int j = 0; j < data.ny - 1; j++) {
                double[] heights = {data.terrain[i][j], data.terrain[i + 1][j], data.terrain[i + 1][j + 1], data.terrain[i][j + 1]};
                double[] xs = {data.xs[i], data.xs[i + 1], data.xs[i + 1], data.xs[i]};
                double[] ys = {data.ys[j], data.ys[j], data.ys[j + 1], data.ys[j + 1]};
                List<double[]> intersections = new ArrayList<>(4);
                for (int edge = 0; edge < 4; edge++) {
                    int next = (edge + 1) % 4;
                    if ((heights[edge] < level) != (heights[next] < level)) {
                        double t = (level - heights[edge]) / (heights[next] - heights[edge]);
                        intersections.add(new double[]{xs[edge] + t * (xs[next] - xs[edge]), ys[edge] + t * (ys[next] - ys[edge])});
                    }
                }
                for (int n = 0; n + 1 < intersections.size(); n += 2) {
                    double[] a = intersections.get(n), b = intersections.get(n + 1);
                    g.draw(new Line2D.Double(data.px(map, a[0]), data.py(map, a[1]), data.px(map, b[0]), data.py(map, b[1])));
                }
            }
        }
    }

    private static void drawShore(Graphics2D g, Case data, Rectangle2D.Double map) {
        g.setColor(new Color(24, 60, 73, 185)); g.setStroke(new BasicStroke(1.65f));
        for (int i = 0; i < data.nx; i++) for (int j = 0; j < data.ny; j++) {
            if (!data.water[i][j]) continue;
            double left = data.xs[i] - data.dx / 2, right = data.xs[i] + data.dx / 2;
            double bottom = data.ys[j] - data.dy / 2, top = data.ys[j] + data.dy / 2;
            if (i > 0 && !data.water[i - 1][j]) segment(g, data, map, left, bottom, left, top);
            if (i + 1 < data.nx && !data.water[i + 1][j]) segment(g, data, map, right, bottom, right, top);
            if (j > 0 && !data.water[i][j - 1]) segment(g, data, map, left, bottom, right, bottom);
            if (j + 1 < data.ny && !data.water[i][j + 1]) segment(g, data, map, left, top, right, top);
        }
    }

    private static void segment(Graphics2D g, Case data, Rectangle2D.Double map, double x1, double y1, double x2, double y2) {
        g.draw(new Line2D.Double(data.px(map, x1), data.py(map, y1), data.px(map, x2), data.py(map, y2)));
    }

    private static void drawArrows(Graphics2D g, Case data, Rectangle2D.Double map, Raster raster) {
        BufferedImage overlay = new BufferedImage(raster.image.getWidth(), raster.image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D arrows = graphics(overlay);
        boolean[][] used = new boolean[data.nx][data.ny];
        for (int a = 0; a < 18; a++) for (int b = 0; b < 18; b++) {
            int i = Math.min(data.nx - 1, (int) Math.floor((a + .5) * data.nx / 18));
            int j = Math.min(data.ny - 1, (int) Math.floor((b + .5) * data.ny / 18));
            if (used[i][j] || !data.water[i][j]) continue;
            used[i][j] = true;
            double sx = data.px(map, data.xs[i]) - map.x, sy = data.py(map, data.ys[j]) - map.y;
            double norm = Math.hypot(data.u[i][j], data.v[i][j]);
            if (norm < CALM_THRESHOLD_MPS) {
                arrows.setColor(new Color(22, 46, 65, 215)); arrows.fillOval((int) sx - 4, (int) sy - 4, 8, 8);
                arrows.setColor(new Color(255, 255, 255, 245)); arrows.fillOval((int) sx - 2, (int) sy - 2, 4, 4); continue;
            }
            double vx = data.u[i][j] / norm * ARROW_LENGTH_PIXELS;
            double vy = -data.v[i][j] / norm * ARROW_LENGTH_PIXELS;
            // Equal-length arrows encode local direction; the common colour scale encodes speed.
            drawVector(arrows, sx - .5 * vx, sy - .5 * vy, sx + .5 * vx, sy + .5 * vy);
        }
        arrows.dispose();
        // Exact raster-mask clipping prevents arrows from being painted over land.
        for (int x = 0; x < overlay.getWidth(); x++) for (int y = 0; y < overlay.getHeight(); y++) {
            if (!raster.water[x][y]) overlay.setRGB(x, y, 0);
        }
        g.drawImage(overlay, (int) map.x, (int) map.y, null);
    }

    private static void drawVector(Graphics2D g, double x1, double y1, double x2, double y2) {
        double length = Math.hypot(x2 - x1, y2 - y1);
        double head = Math.min(11, Math.max(4.2, .24 * length));
        g.setColor(new Color(22, 46, 65, 215)); g.setStroke(new BasicStroke(5.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Double(x1, y1, x2, y2)); arrowHead(g, x2, y2, x2 - x1, y2 - y1, head + 2.1, new Color(22, 46, 65, 215));
        g.setColor(new Color(255, 255, 250, 245)); g.setStroke(new BasicStroke(2.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Double(x1, y1, x2, y2)); arrowHead(g, x2, y2, x2 - x1, y2 - y1, head, new Color(255, 255, 250, 245));
    }

    private static void drawAxes(Graphics2D g, Case data, Rectangle2D.Double map) {
        g.setColor(new Color(106, 130, 142)); g.setStroke(new BasicStroke(1.6f)); g.draw(map);
        double stepX = niceStep((data.xmax - data.xmin) / 5), stepY = niceStep((data.ymax - data.ymin) / 5);
        for (double x = Math.ceil(data.xmin / stepX) * stepX; x <= data.xmax + 1e-8; x += stepX) {
            double px = data.px(map, x); g.setColor(new Color(176, 194, 202));
            g.draw(new Line2D.Double(px, map.y + map.height, px, map.y + map.height + 8));
            centered(g, fmt(x / 1000), (int) px, (int) (map.y + map.height + 38), 26, MUTED, false);
        }
        for (double y = Math.ceil(data.ymin / stepY) * stepY; y <= data.ymax + 1e-8; y += stepY) {
            double py = data.py(map, y); g.setColor(new Color(176, 194, 202));
            g.draw(new Line2D.Double(map.x - 8, py, map.x, py));
            right(g, fmt(y / 1000), (int) map.x - 17, (int) py + 9, 26, MUTED);
        }
        centered(g, "Восток, км", (int) (map.x + map.width / 2), (int) (map.y + map.height + 78), 27, INK, false);
        AffineTransform saved = g.getTransform(); g.rotate(-Math.PI / 2, map.x - 85, map.y + map.height / 2);
        centered(g, "Север, км", (int) map.x - 85, (int) (map.y + map.height / 2), 27, INK, false); g.setTransform(saved);
    }

    private static void drawCompass(Graphics2D g, Rectangle2D.Double map) {
        int x = (int) (map.x + map.width - 72), y = (int) map.y + 18;
        g.setColor(new Color(255, 255, 255, 225)); g.fillRoundRect(x, y, 54, 115, 13, 13);
        centered(g, "С", x + 27, y + 30, 28, INK, true);
        g.setColor(INK); g.setStroke(new BasicStroke(3)); g.drawLine(x + 27, y + 100, x + 27, y + 46);
        arrowHead(g, x + 27, y + 43, 0, -1, 12, INK);
    }

    private static void drawInteriorBoundary(Graphics2D g, Case data, Rectangle2D.Double map) {
        double inset = 1000;
        if (data.xmax - data.xmin <= 2 * inset || data.ymax - data.ymin <= 2 * inset) return;
        double left = data.px(map, data.xmin + inset), right = data.px(map, data.xmax - inset);
        double top = data.py(map, data.ymax - inset), bottom = data.py(map, data.ymin + inset);
        Rectangle2D.Double inner = new Rectangle2D.Double(left, top, right - left, bottom - top);
        float[] dash = {13, 10};
        g.setColor(new Color(255, 255, 255, 195));
        g.setStroke(new BasicStroke(4.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, dash, 0)); g.draw(inner);
        g.setColor(new Color(31, 60, 78, 185));
        g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, dash, 0)); g.draw(inner);
    }

    private static void drawScale(Graphics2D g, Case data, Rectangle2D.Double map) {
        double length = niceStep((data.xmax - data.xmin) / 6);
        double width = length / (data.xmax - data.xmin) * map.width;
        int x = (int) map.x + 22, y = (int) (map.y + map.height) - 31;
        g.setColor(new Color(255, 255, 255, 225)); g.fillRoundRect(x - 11, y - 57, (int) width + 24, 74, 12, 12);
        centered(g, fmt(length / 1000) + " км", (int) (x + width / 2), y - 20, 25, INK, true);
        g.setColor(INK); g.setStroke(new BasicStroke(3));
        g.draw(new Line2D.Double(x, y, x + width, y)); g.drawLine(x, y - 7, x, y + 7); g.drawLine((int) (x + width), y - 7, (int) (x + width), y + 7);
    }

    private static void drawLegend(Graphics2D g, Case data) {
        int x = 100, y = 1450, width = 675;
        text(g, "Горизонтальная скорость, м/с", x, y - 23, 27, INK, true);
        for (int i = 0; i < width; i++) { g.setColor(palette((double) i / (width - 1))); g.fillRect(x + i, y, 1, 28); }
        for (int i = 0; i <= 6; i++) centered(g, Integer.toString(i * 2) + (i == 6 ? "+" : ""), x + i * width / 6, y + 62, 25, MUTED, false);
        drawVector(g, 910, y + 5, 950, y + 5);
        text(g, "направление", 975, y + 14, 27, INK, true);
        text(g, "скорость — цвет", 900, y + 59, 25, MUTED, false);
        g.setColor(new Color(215, 217, 219)); g.fillRect(1435, y - 5, 33, 30);
        text(g, "суша", 1482, y + 19, 26, INK, false);
        if (data.hasCalm) text(g, "Точка: <0,2 м/с", 1435, y + 59, 23, MUTED, false);
        text(g, "Водная область по DEM  ·  уровень " + fmt(data.waterLevel)
            + " м  ·  срез z = " + fmt(data.planeZ) + " м", 100, 1554, 24, MUTED, false);
        right(g, data.nx + " × " + data.ny + "  ·  шаг " + fmt(data.dx) + " м", 1700, 1554, 24, MUTED);
        String note = data.direction % 90 == 0
            ? "* Влияние боковых границ модели усилено. Пунктир — отступ 1 км от края."
            : "Пунктир — отступ 1 км от внешней границы. Общий масштаб скорости для всех направлений.";
        text(g, note, 100, 1586, 22, MUTED, false);
    }

    private static void renderSheet(Path output, List<Case> cases, int columns, int rows,
                                    int width, int height, String filename, boolean overview) throws IOException {
        BufferedImage sheet = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = graphics(sheet); g.setColor(BACKGROUND); g.fillRect(0, 0, width, height);
        int banner = overview ? 85 : 66;
        int titleSize = overview ? 37 : 29;
        String title = overview ? "Верхний Услон · 24 независимых направления · " + fmt(cases.get(0).mastHeight) + " м над водой"
            : String.format(Locale.ROOT, "Верхний Услон · ветер ОТ %03d°–%03d° · ", cases.get(0).direction, cases.get(cases.size() - 1).direction)
                + fmt(cases.get(0).mastHeight) + " м над водой";
        text(g, title, 45, overview ? 54 : 43, titleSize, INK, true);
        int tileWidth = width / columns, tileHeight = (height - banner) / rows;
        for (int n = 0; n < cases.size(); n++) {
            Path path = output.resolve(String.format(Locale.ROOT, "wind-from-%03d.png", cases.get(n).direction));
            BufferedImage image = ImageIO.read(path.toFile());
            if (image == null) throw new IOException("Cannot load individual map: " + path);
            int col = n % columns, row = n / columns;
            double scale = Math.min((double) tileWidth / W, (double) tileHeight / H);
            int dw = (int) Math.round(W * scale), dh = (int) Math.round(H * scale);
            int x = col * tileWidth + (tileWidth - dw) / 2;
            int y = banner + row * tileHeight + (tileHeight - dh) / 2;
            g.drawImage(image, x, y, dw, dh, null); image.flush();
        }
        g.setColor(new Color(209, 220, 228)); g.setStroke(new BasicStroke(2));
        for (int col = 1; col < columns; col++) g.drawLine(col * tileWidth, banner, col * tileWidth, height);
        for (int row = 1; row < rows; row++) g.drawLine(0, banner + row * tileHeight, width, banner + row * tileHeight);
        g.dispose(); write(sheet, output.resolve(filename)); sheet.flush();
    }

    private static void write(BufferedImage image, Path file) throws IOException {
        if (!ImageIO.write(image, "png", file.toFile())) throw new IOException("PNG writer unavailable");
        System.out.println(file); image.flush();
    }

    private static Graphics2D graphics(BufferedImage image) {
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        return g;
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
    private static void arrowHead(Graphics2D g, double x, double y, double vx, double vy, double size, Color color) {
        double norm = Math.hypot(vx, vy); if (norm < 1e-12) return; vx /= norm; vy /= norm;
        Path2D.Double head = new Path2D.Double(); head.moveTo(x, y);
        head.lineTo(x - size * vx + .46 * size * vy, y - size * vy - .46 * size * vx);
        head.lineTo(x - size * vx - .46 * size * vy, y - size * vy + .46 * size * vx); head.closePath();
        g.setColor(color); g.fill(head);
    }
    private static Color palette(double ratio) {
        double position = clamp(ratio, 0, 1) * (WATER_PALETTE.length - 1);
        int i = Math.min(WATER_PALETTE.length - 2, (int) position); double t = position - i;
        Color a = WATER_PALETTE[i], b = WATER_PALETTE[i + 1];
        return new Color((int) Math.round(a.getRed() * (1 - t) + b.getRed() * t),
            (int) Math.round(a.getGreen() * (1 - t) + b.getGreen() * t), (int) Math.round(a.getBlue() * (1 - t) + b.getBlue() * t));
    }
    private static double clamp(double value, double low, double high) { return Math.max(low, Math.min(high, value)); }
    private static double niceStep(double value) {
        if (!(value > 0)) return 1; double power = Math.pow(10, Math.floor(Math.log10(value))), n = value / power;
        return (n >= 5 ? 5 : n >= 2 ? 2 : 1) * power;
    }
    private static String fmt(double value) {
        if (!Double.isFinite(value)) return "—";
        String text = String.format(RU, Math.abs(value) >= 100 ? "%.0f" : "%.2f", value);
        if (text.contains(",")) text = text.replaceAll("0+$", "").replaceAll(",$", "");
        return text.equals("-0") ? "0" : text;
    }

    private static final class Raster {
        final BufferedImage image;
        final boolean[][] water;
        Raster(BufferedImage image, boolean[][] water) { this.image = image; this.water = water; }
    }

    private static final class Case {
        final int direction, nx, ny;
        final double[][] terrain, u, v;
        final boolean[][] water;
        final double[] xs, ys;
        final double dx, dy, xmin, xmax, ymin, ymax;
        final double mastHeight, waterLevel, planeZ, time, inletSpeed;
        final double minTerrain, maxTerrain;
        final boolean hasCalm;

        Case(Path directory, int direction) throws IOException {
            this.direction = direction;
            Properties metadata = new Properties();
            try (Reader reader = Files.newBufferedReader(directory.resolve("metadata.properties"), StandardCharsets.UTF_8)) { metadata.load(reader); }
            nx = integer(metadata, "nx"); ny = integer(metadata, "ny");
            if (nx < 2 || ny < 2) throw new IOException("Too small grid in " + directory);
            double from = number(metadata, "wind_from_deg");
            if (Math.abs(from - direction) > 1e-6) throw new IOException("Direction mismatch in " + directory + ": " + from);
            mastHeight = number(metadata, "mast_height_m"); waterLevel = number(metadata, "water_level_m");
            planeZ = number(metadata, "mast_plane_z_m"); time = number(metadata, "time_s"); inletSpeed = number(metadata, "wind_speed_mps");
            if (Math.abs(planeZ - waterLevel - mastHeight) > 1e-6) throw new IOException("Inconsistent mast plane elevation in " + directory);
            terrain = field(nx, ny); u = field(nx, ny); v = field(nx, ny); water = new boolean[nx][ny];
            xs = new double[nx]; ys = new double[ny]; Arrays.fill(xs, Double.NaN); Arrays.fill(ys, Double.NaN);
            Csv terrainFile = Csv.read(directory.resolve("terrain.csv"));
            for (double[] row : terrainFile.rows) {
                int i = terrainFile.index(row, "ix", nx), j = terrainFile.index(row, "iy", ny);
                xs[i] = terrainFile.get(row, "x_m"); ys[j] = terrainFile.get(row, "y_m"); terrain[i][j] = terrainFile.get(row, "elevation_m");
            }
            dx = validateAxis(xs, "x_m"); dy = validateAxis(ys, "y_m");
            xmin = xs[0] - dx / 2; xmax = xs[nx - 1] + dx / 2; ymin = ys[0] - dy / 2; ymax = ys[ny - 1] + dy / 2;
            double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
            for (double[] column : terrain) for (double z : column) {
                if (!Double.isFinite(z)) throw new IOException("Incomplete terrain grid in " + directory);
                min = Math.min(min, z); max = Math.max(max, z);
            }
            minTerrain = min; maxTerrain = max;
            Csv fieldFile = Csv.read(directory.resolve("mast-water.csv"));
            boolean[][] seen = new boolean[nx][ny]; int waterCount = 0; boolean calm = false;
            for (double[] row : fieldFile.rows) {
                int i = fieldFile.index(row, "ix", nx), j = fieldFile.index(row, "iy", ny);
                if (seen[i][j]) throw new IOException("Duplicate mast field cell in " + directory); seen[i][j] = true;
                double mask = fieldFile.get(row, "water_mask");
                if (mask != 0 && mask != 1) throw new IOException("water_mask must be 0 or 1 in " + directory);
                water[i][j] = mask == 1;
                if (!water[i][j]) continue;
                waterCount++;
                u[i][j] = fieldFile.get(row, "u_mps"); v[i][j] = fieldFile.get(row, "v_mps");
                if (!Double.isFinite(u[i][j]) || !Double.isFinite(v[i][j])) throw new IOException("Non-finite water velocity in " + directory);
                if (Math.hypot(u[i][j], v[i][j]) < CALM_THRESHOLD_MPS) calm = true;
                double z = fieldFile.get(row, "z_m");
                if (!Double.isFinite(z) || Math.abs(z - planeZ) > 1e-5) throw new IOException("Water field is not on the declared fixed plane in " + directory);
                if (Math.abs(fieldFile.get(row, "x_m") - xs[i]) > 1e-5 || Math.abs(fieldFile.get(row, "y_m") - ys[j]) > 1e-5) {
                    throw new IOException("Coordinate mismatch between mast and terrain grids in " + directory);
                }
            }
            if (waterCount == 0) throw new IOException("No water cells in " + directory);
            for (boolean[] column : seen) for (boolean value : column) if (!value) throw new IOException("Incomplete mast-water.csv in " + directory);
            hasCalm = calm;
        }

        void requireComparable(Case reference) throws IOException {
            if (nx != reference.nx || ny != reference.ny || Math.abs(dx - reference.dx) > 1e-6 || Math.abs(dy - reference.dy) > 1e-6
                || Math.abs(xmin - reference.xmin) > 1e-6 || Math.abs(ymin - reference.ymin) > 1e-6
                || Math.abs(mastHeight - reference.mastHeight) > 1e-6 || Math.abs(waterLevel - reference.waterLevel) > 1e-6
                || Math.abs(planeZ - reference.planeZ) > 1e-6 || Math.abs(time - reference.time) > 1e-6 || Math.abs(inletSpeed - reference.inletSpeed) > 1e-6) {
                throw new IOException("Non-comparable scenario metadata for direction " + direction);
            }
            for (int i = 0; i < nx; i++) for (int j = 0; j < ny; j++) {
                if (water[i][j] != reference.water[i][j] || Math.abs(terrain[i][j] - reference.terrain[i][j]) > 1e-5) {
                    throw new IOException("Terrain/water masks differ between directions " + direction + " and " + reference.direction);
                }
            }
        }

        int cellX(double x) { return (int) clamp(Math.floor((x - xmin) / dx), 0, nx - 1); }
        int cellY(double y) { return (int) clamp(Math.floor((y - ymin) / dy), 0, ny - 1); }
        double px(Rectangle2D.Double map, double x) { return map.x + (x - xmin) / (xmax - xmin) * map.width; }
        double py(Rectangle2D.Double map, double y) { return map.y + (ymax - y) / (ymax - ymin) * map.height; }

        double sampleTerrain(double x, double y) {
            double gx = clamp((x - xs[0]) / dx, 0, nx - 1), gy = clamp((y - ys[0]) / dy, 0, ny - 1);
            int i = Math.min(nx - 2, (int) gx), j = Math.min(ny - 2, (int) gy);
            double tx = gx - i, ty = gy - j;
            return terrain[i][j] * (1 - tx) * (1 - ty) + terrain[i + 1][j] * tx * (1 - ty)
                + terrain[i][j + 1] * (1 - tx) * ty + terrain[i + 1][j + 1] * tx * ty;
        }

        double[] sampleWaterVelocity(double x, double y) {
            double gx = clamp((x - xs[0]) / dx, 0, nx - 1), gy = clamp((y - ys[0]) / dy, 0, ny - 1);
            int i = Math.min(nx - 2, (int) gx), j = Math.min(ny - 2, (int) gy);
            double tx = gx - i, ty = gy - j, sum = 0, uu = 0, vv = 0;
            for (int a = 0; a <= 1; a++) for (int b = 0; b <= 1; b++) {
                if (!water[i + a][j + b]) continue;
                double weight = (a == 0 ? 1 - tx : tx) * (b == 0 ? 1 - ty : ty);
                sum += weight; uu += weight * u[i + a][j + b]; vv += weight * v[i + a][j + b];
            }
            if (sum > 1e-12) return new double[]{uu / sum, vv / sum};
            int ci = cellX(x), cj = cellY(y); return new double[]{u[ci][cj], v[ci][cj]};
        }
    }

    private static double[][] field(int nx, int ny) { double[][] result = new double[nx][ny]; for (double[] column : result) Arrays.fill(column, Double.NaN); return result; }
    private static double number(Properties properties, String key) throws IOException {
        try { double value = Double.parseDouble(properties.getProperty(key)); if (!Double.isFinite(value)) throw new NumberFormatException(); return value; }
        catch (RuntimeException error) { throw new IOException("Missing or invalid metadata: " + key, error); }
    }
    private static int integer(Properties properties, String key) throws IOException {
        double value = number(properties, key); int integer = (int) value;
        if (value != integer) throw new IOException("Non-integer metadata: " + key); return integer;
    }
    private static double validateAxis(double[] axis, String name) throws IOException {
        double step = (axis[axis.length - 1] - axis[0]) / (axis.length - 1);
        if (!Double.isFinite(step) || step <= 0) throw new IOException("Invalid " + name + " axis");
        for (int i = 0; i < axis.length; i++) {
            if (!Double.isFinite(axis[i]) || Math.abs(axis[i] - axis[0] - i * step) > 1e-5 * Math.max(1, step)) throw new IOException("Nonuniform " + name + " axis");
        }
        return step;
    }

    private static final class Csv {
        final String[] headers;
        final List<double[]> rows;
        Csv(String[] headers, List<double[]> rows) { this.headers = headers; this.rows = rows; }
        static Csv read(Path file) throws IOException {
            try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                String first = reader.readLine(); if (first == null) throw new IOException("Empty CSV: " + file);
                String[] headers = first.replace("\uFEFF", "").trim().split(",", -1);
                for (int i = 0; i < headers.length; i++) headers[i] = headers[i].trim();
                List<double[]> rows = new ArrayList<>(); String line; int lineNumber = 1;
                while ((line = reader.readLine()) != null) {
                    lineNumber++; if (line.trim().isEmpty() || line.startsWith("#")) continue;
                    String[] parts = line.trim().split(",", -1);
                    if (parts.length != headers.length) throw new IOException("Wrong CSV column count: " + file + ":" + lineNumber);
                    double[] row = new double[parts.length];
                    try {
                        for (int i = 0; i < parts.length; i++) row[i] = parts[i].trim().isEmpty() ? Double.NaN : Double.parseDouble(parts[i].trim());
                    } catch (NumberFormatException error) { throw new IOException("Invalid numeric CSV: " + file + ":" + lineNumber, error); }
                    rows.add(row);
                }
                return new Csv(headers, rows);
            }
        }
        double get(double[] row, String column) throws IOException {
            for (int i = 0; i < headers.length; i++) if (headers[i].equals(column)) return row[i];
            throw new IOException("Missing CSV column: " + column);
        }
        int index(double[] row, String column, int bound) throws IOException {
            double value = get(row, column); int index = (int) value;
            if (value != index || index < 0 || index >= bound) throw new IOException("Invalid grid index: " + column + "=" + value);
            return index;
        }
    }
}
