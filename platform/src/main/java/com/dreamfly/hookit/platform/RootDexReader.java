package com.dreamfly.hookit.platform;

import android.os.SystemClock;
import com.dreamfly.hookit.core.DexHeader;
import com.dreamfly.hookit.core.DumpLimits;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.DataInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** app_process entry point. Reads only the UID-verified host; output is a bounded binary stream. */
public final class RootDexReader {
    public static final int MAGIC = 0x48445831;
    private static final int HEADER_SIZE = DexHeader.CONTAINER_HEADER_SIZE;
    private static final long MAX_DEX = DumpLimits.MAX_DEX;
    private static final long MAX_TOTAL = DumpLimits.MAX_TOTAL;
    private static final int MAX_FILES = DumpLimits.MAX_FILES;

    public static void main(String[] args) {
        try {
            if (args.length != 6) throw new IOException("Invalid root dump request");
            int pid = Integer.parseInt(args[0]);
            int uid = Integer.parseInt(args[1]);
            String packageName = args[2];
            int width = Integer.parseInt(args[3]);
            long deadline = Long.parseLong(args[4]);
            if (!(args[5].equals("0") || args[5].equals("1"))) throw new IOException("Invalid scan mode");
            if (pid <= 0 || uid < 10000 || (width != 4 && width != 8))
                throw new IOException("Invalid root dump target");
            if (!packageName.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+"))
                throw new IOException("Invalid root dump package");
            long[] cookies = readCandidates(new DataInputStream(System.in));
            Thread liveness = new Thread(() -> {
                try { System.in.read(); } catch (IOException ignored) { }
                System.exit(2);
            }, "Hookit-root-liveness");
            liveness.setDaemon(true);
            liveness.start();
            Thread timeout = new Thread(() -> {
                try { Thread.sleep(Math.max(1, deadline - SystemClock.elapsedRealtime())); }
                catch (InterruptedException ignored) { return; }
                System.exit(2);
            }, "Hookit-root-deadline");
            timeout.setDaemon(true);
            timeout.start();
            checkHost(pid, uid, packageName, deadline);
            List<long[]> regions = maps(pid);
            Set<Long> seen = new HashSet<>();
            byte[] header = new byte[HEADER_SIZE];
            byte[] buffer = new byte[65536];
            byte[] pointers = new byte[width * 32];
            ByteBuffer pointerView = ByteBuffer.wrap(pointers).order(ByteOrder.LITTLE_ENDIAN);
            long[] candidates = new long[33];
            long total = 0;
            int files = 0;
            try (RandomAccessFile memory = new RandomAccessFile("/proc/" + pid + "/mem", "r");
                 DataOutputStream output = new DataOutputStream(new BufferedOutputStream(System.out, 65536))) {
                output.writeInt(MAGIC);
                // Mapping search is also used when ART does not expose any cookie field. This is
                // the common failure mode on newer ART releases and on custom DexFile wrappers.
                List<Long> roots = new ArrayList<>();
                for (long cookie : cookies) roots.add(cookie);
                // Broad memory search is opt-in; ART owners remain the default candidates.
                if (args[5].equals("1")) roots.addAll(mappingCandidates(memory, regions, deadline, pid, uid, packageName));
                Set<String> hashes = new HashSet<>();
                for (int root = 0; root < roots.size(); root++) {
                    long cookie = canonicalPointer(roots.get(root));
                    if (cookie == 0) continue;
                    checkHost(pid, uid, packageName, deadline);
                    // Some ART builds expose the data pointer itself rather than art::DexFile.
                    // Keep the cookie as a candidate, then inspect the full pointer area used by
                    // the in-process reader so ROOT fallback sees the same loader layouts.
                    int candidateCount = 0;
                    candidates[candidateCount++] = cookie;
                    if (readable(regions, cookie, width * 32L)) {
                        boolean pointersRead = true;
                        try { memory.seek(cookie); memory.readFully(pointers); }
                        catch (IOException error) {
                            if (permissionDenied(error)) throw error;
                            pointersRead = false;
                        }
                        if (pointersRead) {
                            pointerView.rewind();
                            for (int slot = 0; slot < 32; slot++) {
                                candidates[candidateCount++] = width == 8 ? pointerView.getLong() : pointerView.getInt() & 0xffffffffL;
                            }
                        }
                    }
                    for (int candidate = 0; candidate < candidateCount; candidate++) {
                        long address = canonicalPointer(candidates[candidate]);
                        if (address == 0 || seen.contains(address) || !readable(regions, address, DexHeader.SIZE)) continue;
                        try { readHeader(memory, address, header); }
                        catch (IOException error) {
                            if (permissionDenied(error)) throw error;
                            continue;
                        }
                        int size = dexSize(header);
                        if (size == 0 || !readable(regions, address, size)) continue;
                        seen.add(address);
                        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
                        try {
                            memory.seek(address + 32);
                            int left = size - 32;
                            long nextIdentityCheck = 0;
                            while (left > 0) {
                                long now = SystemClock.elapsedRealtime();
                                if (now >= deadline) throw new IOException("Root dump timed out");
                                // As in the transfer below, check the deadline for every chunk but
                                // avoid reopening two /proc files for every 64 KiB of a large DEX.
                                if (now >= nextIdentityCheck) {
                                    checkHost(pid, uid, packageName, deadline);
                                    nextIdentityCheck = now + 250;
                                }
                                int count = Math.min(buffer.length, left);
                                memory.readFully(buffer, 0, count);
                                digest.update(buffer, 0, count);
                                left -= count;
                            }
                        } catch (IOException error) {
                            if (permissionDenied(error)) throw error;
                            // Nothing has entered the output protocol yet, so an unmapped
                            // candidate can be skipped without discarding later readable DEX.
                            checkHost(pid, uid, packageName, deadline);
                            continue;
                        }
                        if (!hashes.add(java.util.Arrays.toString(digest.digest()))) continue;
                        if (++files > MAX_FILES || total + size > MAX_TOTAL)
                            throw new IOException("Root dump exceeds its budget");
                        output.writeInt(size);
                        memory.seek(address);
                        int remaining = size;
                        long nextIdentityCheck = 0;
                        while (remaining > 0) {
                            long now = SystemClock.elapsedRealtime();
                            if (now >= deadline) throw new IOException("Root dump timed out");
                            if (now >= nextIdentityCheck) {
                                checkHost(pid, uid, packageName, deadline);
                                nextIdentityCheck = now + 250;
                            }
                            int count = Math.min(buffer.length, remaining);
                            memory.readFully(buffer, 0, count);
                            output.write(buffer, 0, count);
                            remaining -= count;
                        }
                        total += size;
                        output.flush();
                    }
                }
                output.writeInt(0);
                output.flush();
            }
        } catch (Exception error) {
            System.err.println("Hookit root dump: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            System.exit(1);
        }
    }

    static long[] readCookies(DataInputStream input) throws IOException {
        long[] values = readCandidates(input);
        if (values.length == 0) throw new IOException("Invalid root dump cookie budget");
        return values;
    }

    private static long[] readCandidates(DataInputStream input) throws IOException {
        if (input.readInt() != MAGIC) throw new IOException("Invalid root dump handshake");
        int count = input.readInt();
        if (count < 0 || count > 8192) throw new IOException("Invalid root dump cookie budget");
        long[] cookies = new long[count];
        for (int index = 0; index < count; index++) cookies[index] = input.readLong();
        return cookies;
    }

    private static void checkHost(int pid, int uid, String packageName, long deadline) throws IOException {
        if (SystemClock.elapsedRealtime() >= deadline) throw new IOException("Root dump timed out");
        boolean uidVerified = false;
        try (BufferedReader status = new BufferedReader(new FileReader("/proc/" + pid + "/status"))) {
            String line;
            while ((line = status.readLine()) != null) {
                if (line.startsWith("Uid:")) {
                    String[] ids = line.substring(4).trim().split("\\s+");
                    if (ids.length < 2 || Integer.parseInt(ids[0]) != uid || Integer.parseInt(ids[1]) != uid)
                        throw new IOException("Host UID changed");
                    uidVerified = true;
                    break;
                }
            }
        }
        if (!uidVerified) throw new IOException("Host UID is unavailable");
        String commandLine;
        try (java.io.FileInputStream input = new java.io.FileInputStream("/proc/" + pid + "/cmdline")) {
            byte[] bytes = new byte[512];
            int size = input.read(bytes);
            if (size <= 0) throw new IOException("Host command line is unavailable");
            int end = 0;
            while (end < size && bytes[end] != 0) end++;
            commandLine = new String(bytes, 0, end, java.nio.charset.StandardCharsets.UTF_8);
        }
        if (!(commandLine.equals(packageName) || commandLine.startsWith(packageName + ":")))
            throw new IOException("Host package changed");
    }

    private static List<long[]> maps(int pid) throws IOException {
        List<long[]> regions = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/" + pid + "/maps"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String lower = line.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("/apex/") || lower.contains("/system/") || lower.contains("/vendor/") ||
                        lower.contains("/data/dalvik-cache/") || lower.contains("/com.dreamfly.hookit-")) continue;
                long[] region = readableRegion(line);
                if (region != null) regions.add(region);
            }
        }
        return regions;
    }

    static long[] readableRegion(String line) {
        String[] parts = line.trim().split("\\s+", 3);
        if (parts.length < 2 || !parts[1].startsWith("r")) return null;
        String[] bounds = parts[0].split("-");
        if (bounds.length != 2) return null;
        try {
            long start = Long.parseUnsignedLong(bounds[0], 16);
            long end = Long.parseUnsignedLong(bounds[1], 16);
            return start > 0 && end > start ? new long[] {start, end} : null;
        } catch (NumberFormatException ignored) { return null; }
    }

    static boolean readable(List<long[]> regions, long address, long size) {
        if (address <= 0 || size <= 0 || address > Long.MAX_VALUE - size) return false;
        long cursor = address;
        for (long[] region : regions) {
            if (region[1] <= cursor) continue;
            if (region[0] > cursor) return false;
            cursor = region[1];
            if (cursor >= address + size) return true;
        }
        return false;
    }

    static boolean permissionDenied(Throwable error) {
        Set<Throwable> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        for (Throwable current = error; current != null && visited.add(current); current = current.getCause()) {
            String message = current.getMessage();
            if (message == null) continue;
            String lower = message.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("eacces") || lower.contains("eperm") ||
                    lower.contains("permission denied") || lower.contains("operation not permitted")) return true;
        }
        return false;
    }

    static int dexSize(byte[] header) {
        if (header.length < DexHeader.SIZE) return 0;
        DexHeader.Probe probe = DexHeader.INSTANCE.probe(header, MAX_DEX);
        return probe.getStrict() && probe.getFormat() == DexHeader.Format.DEX ? probe.getSize() : 0;
    }

    /** Match the in-process reader: tags are stripped only for fault-reporting kernel reads. */
    static long canonicalPointer(long value) {
        long address = value & 0x00ff_ffff_ffff_ffffL;
        return address >= 0x10000L && address <= 0x0000_ffff_ffff_ffffL && (address & 3L) == 0 ? address : 0;
    }

    /** A legacy 112-byte header may occupy the last readable bytes of a mapping. */
    static void readHeader(RandomAccessFile memory, long address, byte[] header) throws IOException {
        memory.seek(address);
        memory.readFully(header, 0, DexHeader.SIZE);
        java.util.Arrays.fill(header, DexHeader.SIZE, header.length, (byte) 0);
        if (header[4] == '0' && header[5] == '4' && header[6] == '1') {
            memory.readFully(header, DexHeader.SIZE, HEADER_SIZE - DexHeader.SIZE);
        }
    }

    private static List<Long> mappingCandidates(RandomAccessFile memory, List<long[]> regions, long deadline,
                                                 int pid, int uid, String packageName) throws IOException {
        List<Long> result = new ArrayList<>();
        byte[] block = new byte[65536];
        byte[] header = new byte[HEADER_SIZE];
        long budget = 128L * 1024 * 1024;
        long scanDeadline = Math.min(deadline, SystemClock.elapsedRealtime() + 5000);
        for (long[] region : regions) {
            long size = region[1] - region[0];
            if (size < DexHeader.SIZE) continue;
            // Avoid scanning system images and executable libraries; DEX payloads are normally
            // anonymous, private, or file-backed data mappings.
            long address = region[0];
            while (address < region[1] && result.size() < 8192) {
                if (budget <= 0 || SystemClock.elapsedRealtime() >= scanDeadline) return result;
                long remaining = region[1] - address;
                int count = (int) Math.min(Math.min(block.length, remaining), budget);
                budget -= count;
                try { memory.seek(address); memory.readFully(block, 0, count); }
                catch (IOException error) { if (permissionDenied(error)) throw error; address += 4096; continue; }
                for (int offset = 0; offset <= count - 4 && result.size() < 8192; offset += 4) {
                    boolean standard = block[offset] == 'd' && block[offset + 1] == 'e' && block[offset + 2] == 'x' && block[offset + 3] == '\n';
                    boolean compact = block[offset] == 'c' && block[offset + 1] == 'd' && block[offset + 2] == 'e' && block[offset + 3] == 'x';
                    if (!standard && !compact) continue;
                    long candidate = address + offset;
                    if (!readable(regions, candidate, DexHeader.SIZE)) continue;
                    try { readHeader(memory, candidate, header); }
                    catch (IOException error) { if (permissionDenied(error)) throw error; continue; }
                    if (dexSize(header) > 0) result.add(candidate);
                }
                address += count;
            }
            if (result.size() >= 8192) break;
        }
        return result;
    }
}
