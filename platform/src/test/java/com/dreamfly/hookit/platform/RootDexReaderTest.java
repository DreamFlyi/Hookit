package com.dreamfly.hookit.platform;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import static org.junit.Assert.*;

/** Checks memory boundaries and hostile input without needing a rooted Android device. */
public class RootDexReaderTest {
    @Test public void contiguousMappingsAllowDexAndGapsOrOverflowDoNot() {
        assertTrue(RootDexReader.readable(Arrays.asList(new long[] {0x1000, 0x2000}, new long[] {0x2000, 0x3000}), 0x1f00, 0x1100));
        assertFalse(RootDexReader.readable(Arrays.asList(new long[] {0x1000, 0x2000}, new long[] {0x2001, 0x3000}), 0x1f00, 0x1100));
        assertFalse(RootDexReader.readable(Arrays.asList(new long[] {1, Long.MAX_VALUE}), Long.MAX_VALUE - 10, 11));
        assertFalse(RootDexReader.readable(Arrays.asList(new long[] {1, Long.MAX_VALUE}), 0, 112));
        assertFalse(RootDexReader.readable(Arrays.asList(new long[] {1, Long.MAX_VALUE}), 2, -1));
    }

    @Test public void mapsExcludeUnreadableAndMalformedRegions() {
        assertArrayEquals(new long[] {0x1000, 0x2000}, RootDexReader.readableRegion("1000-2000 rw-p 00000000 00:00 0"));
        assertNull(RootDexReader.readableRegion("1000-2000 ---p 00000000 00:00 0"));
        assertNull(RootDexReader.readableRegion("2000-1000 r--p 00000000 00:00 0"));
        assertNull(RootDexReader.readableRegion("broken r--p"));
        assertNull(RootDexReader.readableRegion("fffffffffffffff0-ffffffffffffffff r--p"));
    }

    @Test public void dexHeaderRejectsWrongMagicVersionAndSize() {
        byte[] header = header(4096);
        assertEquals(4096, RootDexReader.dexSize(header));
        header[0] = 'c';
        assertEquals(0, RootDexReader.dexSize(header));
        header = header(4096); header[4] = '9';
        assertEquals(0, RootDexReader.dexSize(header));
        assertEquals(0, RootDexReader.dexSize(header(111)));
        assertEquals(0, RootDexReader.dexSize(header(-1)));
        assertEquals(0, RootDexReader.dexSize(header(128 * 1024 * 1024 + 1)));
        assertEquals(128 * 1024 * 1024, RootDexReader.dexSize(header(128 * 1024 * 1024)));
        byte[] compact = compactHeader(4096);
        assertEquals(0, RootDexReader.dexSize(compact));
        compact[6] = 'x';
        assertEquals(0, RootDexReader.dexSize(compact));
        assertEquals(0, RootDexReader.dexSize(new byte[111]));
    }

    @Test public void rootReaderRejectsMalformedHeadersLikeTheRuntime() {
        byte[] header = header(4096);
        header[6] = '6';
        assertEquals(0, RootDexReader.dexSize(header)); // ART deliberately skipped 036.
        header[6] = '7';
        assertEquals(4096, RootDexReader.dexSize(header));
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putInt(36, 0).putInt(40, 0);
        assertEquals(0, RootDexReader.dexSize(header));
    }

    @Test public void binaryCookiesSupportFullBudgetAndRejectOversizeOrTruncation() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(stream);
        output.writeInt(RootDexReader.MAGIC); output.writeInt(8192);
        for (int index = 0; index < 8192; index++) output.writeLong(Long.MAX_VALUE - index);
        long[] values = RootDexReader.readCookies(new DataInputStream(new ByteArrayInputStream(stream.toByteArray())));
        assertEquals(8192, values.length);
        assertEquals(Long.MAX_VALUE - 8191, values[8191]);
        assertThrows(IOException.class, () -> RootDexReader.readCookies(cookies(0, 1)));
        assertThrows(IOException.class, () -> RootDexReader.readCookies(cookies(RootDexReader.MAGIC, -1)));
        assertThrows(IOException.class, () -> RootDexReader.readCookies(cookies(RootDexReader.MAGIC, 0)));
        assertThrows(IOException.class, () -> RootDexReader.readCookies(cookies(RootDexReader.MAGIC, 8193)));
        assertThrows(IOException.class, () -> RootDexReader.readCookies(cookies(RootDexReader.MAGIC, 1)));
    }

    @Test public void permissionFailuresSurviveNestedWrappers() {
        assertTrue(RootDexReader.permissionDenied(new IOException("read failed", new IOException("EACCES"))));
        assertTrue(RootDexReader.permissionDenied(new SecurityException("Operation not permitted")));
        assertFalse(RootDexReader.permissionDenied(new IOException("short read")));
    }

    @Test public void taggedPointersAreNormalizedAndInvalidPointersNeverEnterMemoryReads() {
        assertEquals(0x20000L, RootDexReader.canonicalPointer(0xab00_0000_0002_0000L));
        assertEquals(0, RootDexReader.canonicalPointer(0x20001L));
        assertEquals(0, RootDexReader.canonicalPointer(-1L));
        assertEquals(0, RootDexReader.canonicalPointer(0xffffL));
    }

    @Test public void legacyHeadersAtMappingBoundariesDoNotRequireContainerBytes() throws Exception {
        File file = File.createTempFile("hookit-root-header", ".bin");
        try (RandomAccessFile memory = new RandomAccessFile(file, "rw")) {
            memory.write(header(112));
            byte[] bytes = new byte[120];
            Arrays.fill(bytes, (byte) 42);
            RootDexReader.readHeader(memory, 0, bytes);
            assertEquals(112, RootDexReader.dexSize(bytes));
            for (int index = 112; index < bytes.length; index++) assertEquals(0, bytes[index]);
            memory.seek(4);
            memory.write(new byte[] {'0', '4', '1'});
            assertThrows(java.io.EOFException.class, () -> RootDexReader.readHeader(memory, 0, bytes));
        } finally { file.delete(); }
    }

    private static byte[] header(int size) {
        byte[] bytes = new byte[112];
        System.arraycopy(new byte[] {'d', 'e', 'x', '\n', '0', '3', '5', 0}, 0, bytes, 0, 8);
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(32, size).putInt(36, 112).putInt(40, 0x12345678);
        return bytes;
    }

    private static byte[] compactHeader(int size) {
        byte[] bytes = new byte[136];
        System.arraycopy(new byte[] {'c', 'd', 'e', 'x', '0', '0', '1', 0}, 0, bytes, 0, 8);
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(32, size).putInt(36, 136).putInt(104, size - 136).putInt(108, 136);
        return bytes;
    }

    private static DataInputStream cookies(int magic, int count) throws IOException {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(stream);
        output.writeInt(magic); output.writeInt(count);
        return new DataInputStream(new ByteArrayInputStream(stream.toByteArray()));
    }
}
