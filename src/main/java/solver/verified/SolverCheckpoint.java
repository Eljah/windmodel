package solver.verified;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * Streaming, double-precision restart state. Call save only between completed
 * steps, with no concurrent mutation of the solver. A successful save atomically
 * replaces one current file; partial temporary files are never load candidates.
 * No velocity/pressure-sized copies are allocated (two bounded 1 MiB buffers).
 * Load verifies the complete file before changing its target, then restores an
 * already constructed solver WITHOUT initialize(). If an I/O error occurs during
 * restoration, discard that target solver. Scratch and multigrid state are rebuilt.
 */
public final class SolverCheckpoint {
    private static final long MAGIC = 0x57494e444d414331L; // WINDMAC1
    private static final int VERSION = 1, BUFFER_BYTES = 1024 * 1024, HASH_BYTES = 32;

    private SolverCheckpoint() { }

    /** Empty mask SHA means that no external mask is used. Paths/output limits are not fingerprints. */
    public static String physicalFingerprint(SimulationConfig c, String terrainSha256,
                                             String waterMaskSha256) throws IOException {
        String terrain = canonicalHash(terrainSha256, false);
        String mask = canonicalHash(waterMaskSha256, true);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF("wind-mac-physics-v1");
            out.writeInt(c.nx); out.writeInt(c.ny); out.writeInt(c.nz);
            out.writeDouble(c.lengthX); out.writeDouble(c.lengthY);
            out.writeDouble(c.zMin); out.writeDouble(c.zMax);
            out.writeDouble(c.speed); out.writeDouble(c.windFromDegrees);
            out.writeDouble(c.viscosity); out.writeDouble(c.density);
            out.writeBoolean(c.freeSlipBottom);
            out.writeDouble(c.dtMax); out.writeDouble(c.cfl);
            out.writeDouble(c.pressureTolerance); out.writeInt(c.pressureMaxIterations);
            out.writeDouble(c.sliceAgl); out.writeDouble(c.mastHeight);
            out.writeDouble(c.waterLevel); out.writeDouble(c.waterMaskMaxTerrain);
            out.writeInt(c.waterMaskNx); out.writeInt(c.waterMaskNy);
            out.writeUTF(terrain); out.writeUTF(mask);
        }
        return hex(digest().digest(bytes.toByteArray()));
    }

    public static Header save(Path path, MacSolver solver, String terrainSha256,
                              String waterMaskSha256) throws IOException {
        Header header = new Header(solver, canonicalHash(terrainSha256, false),
                canonicalHash(waterMaskSha256, true));
        header.validate();
        byte[] prefix = headerBytes(header), transfer = new byte[BUFFER_BYTES];
        long fileBytes = expectedFileBytes(header, prefix.length);
        Path destination = path.toAbsolutePath().normalize();
        Files.createDirectories(destination.getParent());
        Path temporary = Files.createTempFile(destination.getParent(),
                destination.getFileName().toString() + ".partial-", ".tmp");
        boolean moved = false;
        MessageDigest sha = digest();
        byte[] checksum;
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                DigestOutputStream hashed = new DigestOutputStream(
                        new BufferedOutputStream(Channels.newOutputStream(channel), BUFFER_BYTES), sha);
                DataOutputStream out = new DataOutputStream(hashed);
                out.write(prefix);
                writeArray(out, solver.pressure, transfer);
                writeArray(out, solver.u.values, transfer);
                writeArray(out, solver.v.values, transfer);
                writeArray(out, solver.w.values, transfer);
                checksum = sha.digest();
                hashed.on(false); out.write(checksum); out.flush();
                if (channel.size() != fileBytes) throw new IOException("Checkpoint size changed during save");
                channel.force(true);
            }
            // No non-atomic fallback: an existing usable checkpoint must survive a failed replacement.
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            moved = true;
            return header.verified(hex(checksum), fileBytes);
        } finally {
            if (!moved) Files.deleteIfExists(temporary);
        }
    }

    public static Header load(Path path, MacSolver solver, String terrainSha256,
                              String waterMaskSha256) throws IOException {
        if (solver.u.buffer == null || solver.v.buffer == null || solver.w.buffer == null)
            throw new IOException("Checkpoint target has released working buffers; construct a fresh solver");
        String expected = physicalFingerprint(solver.config, terrainSha256, waterMaskSha256);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            // Both passes use the same open file, even if a later save atomically replaces its pathname.
            Header verified = readAndVerify(channel, solver, expected, false);
            channel.position(0);
            Header restored = readAndVerify(channel, solver, expected, true);
            if (!verified.sha256.equals(restored.sha256))
                throw new IOException("Checkpoint changed during restoration; discard the target solver");
            solver.time = restored.time; solver.step = restored.step;
            solver.lastDt = restored.lastDt; solver.lastCfl = restored.lastCfl;
            solver.lastPressureIterations = restored.lastPressureIterations;
            solver.lastPressureResidual = restored.lastPressureResidual;
            solver.lastChange = solver.compactMemory ? Double.NaN : restored.lastChange;
            return restored;
        }
    }

    /** Fully checks integrity and dimensions without constructing or allocating a solver grid. */
    public static Header inspect(Path path) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            return readAndVerify(channel, null, null, false);
        }
    }

    private static Header readAndVerify(FileChannel channel, MacSolver solver,
                                        String expectedFingerprint, boolean restore) throws IOException {
        MessageDigest sha = digest();
        DigestInputStream hashed = new DigestInputStream(
                new BufferedInputStream(Channels.newInputStream(channel), BUFFER_BYTES), sha);
        DataInputStream in = new DataInputStream(hashed);
        Header header = readHeader(in); header.validate();
        long fileBytes = expectedFileBytes(header, headerBytes(header).length);
        if (channel.size() != fileBytes)
            throw new IOException("Checkpoint is truncated or has unexpected trailing bytes: expected "
                    + fileBytes + ", got " + channel.size());
        if (solver != null) {
            if (header.nx != solver.nx || header.ny != solver.ny || header.nz != solver.nz
                    || header.pressureLength != solver.pressure.length
                    || header.uLength != solver.u.values.length || header.vLength != solver.v.values.length
                    || header.wLength != solver.w.values.length)
                throw new IOException("Checkpoint grid/array dimensions differ from target solver");
            if (!header.fingerprint.equals(expectedFingerprint))
                throw new IOException("Checkpoint physical configuration or terrain/water-mask fingerprint differs");
        }
        byte[] transfer = new byte[BUFFER_BYTES];
        if (restore) {
            readArray(in, solver.pressure, transfer); readArray(in, solver.u.values, transfer);
            readArray(in, solver.v.values, transfer); readArray(in, solver.w.values, transfer);
        } else {
            long remaining = 8L * ((long) header.pressureLength + header.uLength + header.vLength + header.wLength);
            while (remaining > 0) {
                int count = (int) Math.min(remaining, transfer.length);
                in.readFully(transfer, 0, count); remaining -= count;
            }
        }
        byte[] actual = sha.digest(), expected = new byte[HASH_BYTES];
        hashed.on(false); in.readFully(expected);
        if (!MessageDigest.isEqual(actual, expected)) throw new IOException("Checkpoint SHA-256 mismatch");
        return header.verified(hex(actual), fileBytes);
    }

    private static void writeArray(DataOutputStream out, double[] values, byte[] transfer) throws IOException {
        java.nio.DoubleBuffer doubles = ByteBuffer.wrap(transfer).order(ByteOrder.BIG_ENDIAN).asDoubleBuffer();
        for (int offset = 0; offset < values.length;) {
            int count = Math.min(values.length - offset, transfer.length / 8);
            doubles.clear(); doubles.put(values, offset, count);
            out.write(transfer, 0, count * 8); offset += count;
        }
    }

    private static void readArray(DataInputStream in, double[] values, byte[] transfer) throws IOException {
        java.nio.DoubleBuffer doubles = ByteBuffer.wrap(transfer).order(ByteOrder.BIG_ENDIAN).asDoubleBuffer();
        for (int offset = 0; offset < values.length;) {
            int count = Math.min(values.length - offset, transfer.length / 8);
            in.readFully(transfer, 0, count * 8); doubles.clear(); doubles.get(values, offset, count);
            offset += count;
        }
    }

    private static byte[] headerBytes(Header h) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(384);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeLong(MAGIC); out.writeInt(VERSION);
            out.writeInt(h.nx); out.writeInt(h.ny); out.writeInt(h.nz);
            out.writeInt(h.pressureLength); out.writeInt(h.uLength); out.writeInt(h.vLength); out.writeInt(h.wLength);
            out.writeDouble(h.time); out.writeInt(h.step); out.writeDouble(h.lastDt); out.writeDouble(h.lastCfl);
            out.writeInt(h.lastPressureIterations); out.writeDouble(h.lastPressureResidual); out.writeDouble(h.lastChange);
            out.writeUTF(h.fingerprint); out.writeUTF(h.terrainSha256); out.writeUTF(h.waterMaskSha256);
        }
        return bytes.toByteArray();
    }

    private static Header readHeader(DataInputStream in) throws IOException {
        if (in.readLong() != MAGIC) throw new IOException("Not a MAC solver checkpoint");
        if (in.readInt() != VERSION) throw new IOException("Unsupported checkpoint version");
        return new Header(in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(),
                in.readInt(), in.readInt(), in.readDouble(), in.readInt(), in.readDouble(), in.readDouble(),
                in.readInt(), in.readDouble(), in.readDouble(), in.readUTF(), in.readUTF(), in.readUTF(), "", 0);
    }

    private static long expectedFileBytes(Header h, int prefixBytes) {
        return prefixBytes + 8L * ((long) h.pressureLength + h.uLength + h.vLength + h.wLength) + HASH_BYTES;
    }

    private static String canonicalHash(String value, boolean optional) throws IOException {
        if (optional && (value == null || value.isEmpty())) return "";
        if (value == null || !value.matches("[0-9a-fA-F]{64}"))
            throw new IOException("Expected a SHA-256 input fingerprint");
        return value.toLowerCase(Locale.ROOT);
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) result.append(String.format(Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }

    public static final class Header {
        public final int version = VERSION;
        public final int nx, ny, nz, pressureLength, uLength, vLength, wLength, step, lastPressureIterations;
        public final double time, lastDt, lastCfl, lastPressureResidual, lastChange;
        public final String fingerprint, terrainSha256, waterMaskSha256;
        /** SHA-256 of header and payload; the checksum footer itself is excluded. */
        public final String sha256;
        public final long fileBytes;

        private Header(MacSolver s, String terrain, String mask) throws IOException {
            this(s.nx, s.ny, s.nz, s.pressure.length, s.u.values.length, s.v.values.length, s.w.values.length,
                    s.time, s.step, s.lastDt, s.lastCfl, s.lastPressureIterations, s.lastPressureResidual,
                    s.lastChange, physicalFingerprint(s.config, terrain, mask), terrain, mask, "", 0);
        }

        private Header(int nx, int ny, int nz, int p, int u, int v, int w, double time, int step,
                       double lastDt, double lastCfl, int iterations, double residual, double change,
                       String fingerprint, String terrain, String mask, String sha, long bytes) {
            this.nx=nx; this.ny=ny; this.nz=nz; pressureLength=p; uLength=u; vLength=v; wLength=w;
            this.time=time; this.step=step; this.lastDt=lastDt; this.lastCfl=lastCfl;
            lastPressureIterations=iterations; lastPressureResidual=residual; lastChange=change;
            this.fingerprint=fingerprint; terrainSha256=terrain; waterMaskSha256=mask; sha256=sha; fileBytes=bytes;
        }

        private Header verified(String sha, long bytes) {
            return new Header(nx, ny, nz, pressureLength, uLength, vLength, wLength, time, step,
                    lastDt, lastCfl, lastPressureIterations, lastPressureResidual, lastChange,
                    fingerprint, terrainSha256, waterMaskSha256, sha, bytes);
        }

        private void validate() throws IOException {
            try { GridResources.validateDimensions(nx, ny, nz); }
            catch (IllegalArgumentException invalid) { throw new IOException("Invalid checkpoint grid", invalid); }
            if (pressureLength != (long) nx*ny*nz || uLength != ((long)nx+1)*ny*nz
                    || vLength != (long)nx*(ny+1L)*nz || wLength != (long)nx*ny*(nz+1L))
                throw new IOException("Invalid checkpoint array dimensions");
            if (!Double.isFinite(time) || time < 0 || step < 0 || !Double.isFinite(lastDt) || lastDt < 0
                    || !Double.isFinite(lastCfl) || lastCfl < 0 || lastPressureIterations < 0
                    || !Double.isFinite(lastPressureResidual) || lastPressureResidual < 0
                    || (!Double.isNaN(lastChange) && (!Double.isFinite(lastChange) || lastChange < 0)))
                throw new IOException("Invalid checkpoint solver state");
            canonicalHash(fingerprint, false); canonicalHash(terrainSha256, false); canonicalHash(waterMaskSha256, true);
        }

        @Override public String toString() {
            return "checkpoint step="+step+" time_s="+time+" bytes="+fileBytes+" sha256="+sha256;
        }
    }
}
