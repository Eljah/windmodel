package solver.verified;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/**
 * Dependency-free, reproducible input preparation for the 22 km expanded case.
 * It reads original Skadi HGT and ESA WorldCover TIFF data; no wind is calculated.
 * Java 11 includes the TIFF ImageIO reader used for a bounded source region.
 */
public final class PrepareExpandedTerrain {
    private static final double CENTER_LAT = 55.730;
    private static final double CENTER_LON = 49.045;
    private static final double HALF_WIDTH = 11000.0;
    private static final int DEFAULT_CELLS = 1056;
    private static final int HGT_N = 3601;
    private static final double WGS84_A = 6378137.0;
    private static final double WGS84_E2 = 6.6943799901413165e-3;
    private static final double PHI = Math.toRadians(CENTER_LAT);
    private static final double DENOM = 1.0 - WGS84_E2 * Math.sin(PHI) * Math.sin(PHI);
    private static final double METERS_PER_DEG_LAT = WGS84_A * (1.0 - WGS84_E2)
            / Math.pow(DENOM, 1.5) * Math.PI / 180.0;
    private static final double METERS_PER_DEG_LON = WGS84_A / Math.sqrt(DENOM)
            * Math.cos(PHI) * Math.PI / 180.0;
    private static final String SKADI = "https://elevation-tiles-prod.s3.amazonaws.com/skadi/N55/";
    private static final String WORLDCOVER = "https://esa-worldcover.s3.eu-central-1.amazonaws.com/"
            + "v200/2021/map/ESA_WorldCover_10m_2021_v200_N54E048_Map.tif";
    private static final Source[] SOURCES = {
        new Source("N55E048.hgt.gz", SKADI + "N55E048.hgt.gz", 4654998L,
                "99fef2bf5d401fc0c549c7a1bfff63b3f6c14814b367139e887ce3298e2736a6"),
        new Source("N55E049.hgt.gz", SKADI + "N55E049.hgt.gz", 3753196L,
                "516293b7b49124b3e1fc87c8b15a679411871ffc0eea5f315e6321be91926dff"),
        new Source("ESA_WorldCover_10m_2021_v200_N54E048_Map.tif", WORLDCOVER, 62741713L,
                "a0b002aff9df48879180c44563447debaa9a80db35818430bd0827fcc8cdffca")
    };

    private PrepareExpandedTerrain() { }

    public static void main(String[] args) throws Exception {
        Path sourceDir = null;
        Path outputDir = null;
        boolean download = false;
        int cells = DEFAULT_CELLS;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--source-dir":
                    sourceDir = Path.of(requireValue(args, ++i));
                    break;
                case "--output-dir":
                    outputDir = Path.of(requireValue(args, ++i));
                    break;
                case "--cells":
                    cells = Integer.parseInt(requireValue(args, ++i));
                    break;
                case "--download":
                    download = true;
                    break;
                case "--help":
                    usage();
                    return;
                default:
                    throw new IllegalArgumentException("Unknown argument: " + args[i]);
            }
        }
        if (sourceDir == null || outputDir == null) {
            usage();
            throw new IllegalArgumentException("Both --source-dir and --output-dir are required");
        }
        if (cells < 2 || cells > 4096) {
            throw new IllegalArgumentException("--cells must be between 2 and 4096");
        }
        Files.createDirectories(sourceDir);
        Files.createDirectories(outputDir);
        for (Source source : SOURCES) {
            prepareSource(sourceDir, source, download);
        }
        short[][] tiles = {readHgt(sourceDir.resolve(SOURCES[0].name)),
                readHgt(sourceDir.resolve(SOURCES[1].name))};
        List<Path> results = new ArrayList<>();
        if (cells == DEFAULT_CELLS) {
            results.add(writeCsv(outputDir, tiles, 132));
            results.add(writeCsv(outputDir, tiles, 264));
        }
        results.add(writeCsv(outputDir, tiles, cells));
        results.add(writeElevations(outputDir, tiles, cells, false));
        results.add(writeElevations(outputDir, tiles, cells, true));
        writeWorldCover(sourceDir.resolve(SOURCES[2].name), outputDir, cells, results);
        writeProvenance(outputDir, sourceDir, cells, results);
        System.out.println("Prepared original-data DEM and geographic masks; no wind calculation was run.");
    }

    private static String requireValue(String[] args, int i) {
        if (i >= args.length) throw new IllegalArgumentException("Missing argument value");
        return args[i];
    }

    private static void usage() {
        System.out.println("PrepareExpandedTerrain --source-dir PATH --output-dir PATH [--download] [--cells 1056]");
        System.out.println("Default: 22 km square, centre 55.730 N / 49.045 E, 1057 DEM nodes per side.");
        System.out.println("--download fetches missing source files only; every source must match its pinned SHA-256.");
    }

    private static void prepareSource(Path directory, Source source, boolean download)
            throws IOException, InterruptedException {
        Path file = directory.resolve(source.name);
        if (!Files.isRegularFile(file)) {
            if (!download) throw new IOException("Missing source; use --download or provide " + file);
            Path temporary = directory.resolve(source.name + ".part");
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30))
                    .followRedirects(HttpClient.Redirect.NORMAL).build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(source.url))
                    .timeout(Duration.ofMinutes(5)).GET().build();
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream input = response.body()) {
                if (response.statusCode() != 200) throw new IOException("Source HTTP " + response.statusCode());
                Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            verify(temporary, source);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
        verify(file, source);
        System.out.println("Verified source SHA-256: " + source.name);
    }

    private static void verify(Path path, Source source) throws IOException {
        if (Files.size(path) != source.size || !sha256(path).equals(source.sha256)) {
            throw new IOException("Source differs from pinned data; refusing silently changed input: " + path);
        }
    }

    private static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = new BufferedInputStream(Files.newInputStream(path))) {
                byte[] buffer = new byte[1024 * 1024];
                int n;
                while ((n = input.read(buffer)) != -1) digest.update(buffer, 0, n);
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest.digest()) {
                hex.append(Character.forDigit((value >>> 4) & 15, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static short[] readHgt(Path path) throws IOException {
        byte[] raw;
        try (InputStream input = new GZIPInputStream(Files.newInputStream(path))) {
            raw = input.readAllBytes();
        }
        if (raw.length != HGT_N * HGT_N * 2) throw new IOException("Wrong HGT byte count: " + path);
        short[] values = new short[HGT_N * HGT_N];
        ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN).asShortBuffer().get(values);
        return values;
    }

    private static double sample(short[][] tiles, double latitude, double longitude) {
        int west = (int) Math.floor(longitude);
        if (west < 48 || west > 49 || latitude < 55.0 || latitude > 56.0) {
            throw new IllegalArgumentException("Coordinate outside provided original HGT tiles");
        }
        double gx = (longitude - west) * 3600.0;
        double gy = (56.0 - latitude) * 3600.0;
        int x = Math.min(3599, (int) Math.floor(gx));
        int y = Math.min(3599, (int) Math.floor(gy));
        double fx = gx - x, fy = gy - y;
        short[] tile = tiles[west - 48];
        int index = y * HGT_N + x;
        int a = tile[index], b = tile[index + 1], c = tile[index + HGT_N], d = tile[index + HGT_N + 1];
        if (a == -32768 || b == -32768 || c == -32768 || d == -32768) {
            throw new IllegalArgumentException("HGT void in interpolation stencil; no synthetic fallback");
        }
        return (a * (1.0 - fx) + b * fx) * (1.0 - fy)
                + (c * (1.0 - fx) + d * fx) * fy;
    }

    private static double position(int index, int cells, boolean centred) {
        return -HALF_WIDTH + (index + (centred ? 0.5 : 0.0)) * (2.0 * HALF_WIDTH / cells);
    }

    private static Path writeCsv(Path directory, short[][] tiles, int cells) throws IOException {
        int nodes = cells + 1;
        Path path = directory.resolve("verkhny_uslon_expanded_dem_" + nodes + ".csv");
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            writer.write("ix,iy,x_m,y_m,latitude,longitude,elevation_m\n");
            for (int y = 0; y < nodes; y++) {
                double ym = position(y, cells, false), lat = CENTER_LAT + ym / METERS_PER_DEG_LAT;
                for (int x = 0; x < nodes; x++) {
                    double xm = position(x, cells, false), lon = CENTER_LON + xm / METERS_PER_DEG_LON;
                    writer.write(String.format(Locale.ROOT, "%d,%d,%.9f,%.9f,%.12f,%.12f,%.6f\n",
                            x, y, xm, ym, lat, lon, sample(tiles, lat, lon)));
                }
            }
        }
        System.out.println("Wrote " + nodes + " x " + nodes + " DEM: " + path);
        return path;
    }

    private static Path writeElevations(Path directory, short[][] tiles, int cells, boolean centred)
            throws IOException {
        int width = centred ? cells : cells + 1;
        Path path = directory.resolve("elevation_" + (centred ? "centres_" : "nodes_") + width + ".f32");
        try (OutputStream output = new BufferedOutputStream(Files.newOutputStream(path))) {
            for (int y = 0; y < width; y++) {
                double lat = CENTER_LAT + position(y, cells, centred) / METERS_PER_DEG_LAT;
                for (int x = 0; x < width; x++) {
                    double lon = CENTER_LON + position(x, cells, centred) / METERS_PER_DEG_LON;
                    int bits = Float.floatToIntBits((float) sample(tiles, lat, lon));
                    output.write(bits & 255);
                    output.write((bits >>> 8) & 255);
                    output.write((bits >>> 16) & 255);
                    output.write((bits >>> 24) & 255);
                }
            }
        }
        return path;
    }

    private static void writeWorldCover(Path input, Path directory, int cells, List<Path> results)
            throws IOException {
        // The pinned N54E048 WorldCover tile has an exact EPSG:4326 extent
        // [48,54,51,57], 36000 x 36000 pixel areas. Its TIFF is read in a bounded
        // region; a 1.3 GB full-worldcover raster is never allocated.
        final double pixelsPerDegree = 12000.0;
        double west = CENTER_LON - HALF_WIDTH / METERS_PER_DEG_LON;
        double east = CENTER_LON + HALF_WIDTH / METERS_PER_DEG_LON;
        double south = CENTER_LAT - HALF_WIDTH / METERS_PER_DEG_LAT;
        double north = CENTER_LAT + HALF_WIDTH / METERS_PER_DEG_LAT;
        int firstX = (int) Math.floor((west - 48.0) * pixelsPerDegree);
        int lastX = (int) Math.floor((east - 48.0) * pixelsPerDegree);
        int firstY = (int) Math.floor((57.0 - north) * pixelsPerDegree);
        int lastY = (int) Math.floor((57.0 - south) * pixelsPerDegree);
        Rectangle region = new Rectangle(firstX, firstY, lastX-firstX+1, lastY-firstY+1);
        ImageIO.setUseCache(false);
        BufferedImage image;
        try (ImageInputStream stream = ImageIO.createImageInputStream(input.toFile())) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IOException("No Java ImageIO TIFF reader is installed");
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream);
                if (reader.getWidth(0) != 36000 || reader.getHeight(0) != 36000) {
                    throw new IOException("Pinned WorldCover tile dimensions do not match its known grid");
                }
                ImageReadParam param = reader.getDefaultReadParam();
                param.setSourceRegion(region);
                image = reader.read(0, param);
            } finally {
                reader.dispose();
            }
        }
        Raster raster = image.getRaster();
        Path landcoverPath = directory.resolve("landcover_" + cells + ".u8");
        Path waterPath = directory.resolve("water_mask_" + cells + ".u8");
        long waterCount = 0;
        try (OutputStream cover = new BufferedOutputStream(Files.newOutputStream(landcoverPath));
             OutputStream water = new BufferedOutputStream(Files.newOutputStream(waterPath))) {
            for (int y = 0; y < cells; y++) {
                double lat = CENTER_LAT + position(y, cells, true) / METERS_PER_DEG_LAT;
                int sy = (int) Math.floor((57.0-lat)*pixelsPerDegree) - firstY;
                for (int x = 0; x < cells; x++) {
                    double lon = CENTER_LON + position(x, cells, true) / METERS_PER_DEG_LON;
                    int sx = (int) Math.floor((lon-48.0)*pixelsPerDegree) - firstX;
                    int value = raster.getSample(sx, sy, 0);
                    if (value == 0) throw new IOException("WorldCover nodata in requested area");
                    cover.write(value);
                    water.write(value == 80 ? 1 : 0);
                    if (value == 80) waterCount++;
                }
            }
        }
        results.add(landcoverPath);
        results.add(waterPath);
        System.out.println("Prepared geographic water mask; water cells = " + waterCount);
    }

    private static void writeProvenance(Path directory, Path sources, int cells, List<Path> results)
            throws IOException {
        StringBuilder json = new StringBuilder("{\n");
        json.append("  \"generator\":\"solver.verified.PrepareExpandedTerrain\",\n")
            .append("  \"centre_latitude\":").append(CENTER_LAT).append(",\n")
            .append("  \"centre_longitude\":").append(CENTER_LON).append(",\n")
            .append("  \"width_m\":22000.0,\n  \"height_m\":22000.0,\n")
            .append("  \"cells_per_side\":").append(cells).append(",\n")
            .append("  \"cell_spacing_m\":").append(22000.0/cells).append(",\n")
            .append("  \"meters_per_degree_latitude\":").append(METERS_PER_DEG_LAT).append(",\n")
            .append("  \"meters_per_degree_longitude\":").append(METERS_PER_DEG_LON).append(",\n")
            .append("  \"vertical_datum\":\"EGM96; unchanged Skadi/SRTM source\",\n")
            .append("  \"binary_order\":\"iy*nx+ix; iy=0 south, ix=0 west; float32 little-endian\",\n")
            .append("  \"dem_resampling\":\"Bilinear; void stencils rejected; no smoothing or normalization\",\n")
            .append("  \"mask_resampling\":\"WorldCover2021 v200 nearest cell centre; class80 water\",\n")
            .append("  \"water_level_warning\":\"Masks are geography only; no current lake level is inferred or assigned\",\n")
            .append("  \"attribution\":[\"SRTM data courtesy of the U.S. Geological Survey. Mapzen / Tilezen Terrain Tiles.\",\"© ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium\"],\n")
            .append("  \"sources\":[\n");
        for (int i = 0; i < SOURCES.length; i++) {
            Source source = SOURCES[i];
            if (i > 0) json.append(",\n");
            json.append("    {\"file\":\"").append(source.name).append("\",\"url\":\"")
                .append(source.url).append("\",\"sha256\":\"").append(source.sha256)
                .append("\",\"bytes\":").append(Files.size(sources.resolve(source.name))).append('}');
        }
        json.append("\n  ],\n  \"outputs\":[\n");
        for (int i = 0; i < results.size(); i++) {
            Path path = results.get(i);
            if (i > 0) json.append(",\n");
            json.append("    {\"file\":\"").append(path.getFileName()).append("\",\"sha256\":\"")
                .append(sha256(path)).append("\",\"bytes\":").append(Files.size(path)).append('}');
        }
        json.append("\n  ]\n}\n");
        Files.writeString(directory.resolve("java_preparation_provenance.json"), json, StandardCharsets.UTF_8);
    }

    private static final class Source {
        final String name;
        final String url;
        final long size;
        final String sha256;

        Source(String name, String url, long size, String sha256) {
            this.name = name;
            this.url = url;
            this.size = size;
            this.sha256 = sha256;
        }
    }
}
