package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DexClassNamesTest {
    @Test fun readsEverySupportedStandardDexVersionWithoutCallingArt() {
        for (version in listOf("035", "037", "038", "039", "040", "041")) {
            val bytes = image(version, "Lhost/Feature;", "Lhost/Unicode\u4e2d\u6587;")
            assertEquals(listOf("host.Feature", "host.Unicode\u4e2d\u6587"), parser(bytes).read(BASE, bytes.size))
        }
    }

    @Test fun unsupportedDexVersionsRemainIoFailures() {
        for (version in listOf("031", "036", "042", "999")) {
            val bytes = image(version, "Lhost/Feature;")
            expectIo { parser(bytes).read(BASE, bytes.size) }
        }
    }

    @Test fun rejectsMalformedOffsetsIndicesAndStringLengths() {
        val valid = image("039", "Lhost/Feature;")
        for ((offset, value) in listOf(100 to Int.MAX_VALUE, 120 to Int.MAX_VALUE,
            124 to 1, 128 to 1, 120 to (valid.size - 1))) {
            val broken = valid.copyOf()
            ByteBuffer.wrap(broken).order(ByteOrder.LITTLE_ENDIAN).putInt(offset, value)
            expectIo { parser(broken).read(BASE, broken.size) }
        }
        val invalidLength = valid.copyOf()
        invalidLength[160] = 127
        expectIo { parser(invalidLength).read(BASE, invalidLength.size) }
    }

    @Test fun mappingChangesBecomeAnIoFailureAndNeverAnUnsafeDereference() {
        val bytes = image("039", "Lhost/Feature;").copyOf(8192)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(32, bytes.size); putInt(120, 4096)
        }
        val parser = DexClassNames(object : MemoryReader {
            override fun read(address: Long, buffer: ByteArray, size: Int): Boolean {
                if (address >= BASE + 4096) return false
                bytes.copyInto(buffer, 0, (address - BASE).toInt(), (address - BASE).toInt() + size)
                return true
            }
        }, {})
        expectIo { parser.read(BASE, bytes.size) }
    }

    @Test fun cancellationAndAddressOverflowAreCheckedBeforeFurtherReads() {
        val bytes = image("039", "Lhost/Feature;")
        var checks = 0
        val parser = DexClassNames(memory(bytes)) { checks++; throw IllegalStateException("cancelled") }
        try { parser.read(BASE, bytes.size); fail("expected cancellation") } catch (_: IllegalStateException) { }
        assertEquals(1, checks)
        expectIo { parser.read(Long.MAX_VALUE - 1, bytes.size) }
    }

    @Test fun classCandidatesKeepTheOwningLoaderAndUseIdentity() {
        fun loader() = object : ClassLoader(javaClass.classLoader) {
            override fun equals(other: Any?) = other is ClassLoader
            override fun hashCode() = 0
        }
        val first = loader(); val second = loader()
        val bytes = image("039", "Lhost/Feature;")
        val names = parser(bytes).read(BASE, bytes.size)
        val queue = DexRefillQueue<DexDiscovery.Target>()
        queue.offer(names.map { DexDiscovery.Target(it, first) } + names.map { DexDiscovery.Target(it, second) })
        assertSame(first, queue.poll()?.loader)
        assertSame(second, queue.poll()?.loader)
        assertNull(queue.poll())
    }

    private fun parser(bytes: ByteArray) = DexClassNames(memory(bytes), {})
    private fun memory(bytes: ByteArray) = object : MemoryReader {
        override fun read(address: Long, buffer: ByteArray, size: Int): Boolean {
            if (address < BASE || address + size > BASE + bytes.size || size > 65536) return false
            bytes.copyInto(buffer, 0, (address - BASE).toInt(), (address - BASE).toInt() + size)
            return true
        }
    }

    private fun image(version: String, vararg descriptors: String): ByteArray {
        val strings = ByteArrayOutputStream()
        val positions = descriptors.map { descriptor ->
            val offset = strings.size()
            val encoded = ByteArrayOutputStream().also { DataOutputStream(it).writeUTF(descriptor) }.toByteArray()
            require(descriptor.length < 128)
            strings.write(descriptor.length); strings.write(encoded, 2, encoded.size - 2); strings.write(0)
            offset
        }
        val stringIds = 120
        val typeIds = stringIds + descriptors.size * 4
        val classDefs = typeIds + descriptors.size * 4
        val data = classDefs + descriptors.size * 32
        return ByteArray(data + strings.size()).also { bytes ->
            "dex\n$version\u0000".toByteArray().copyInto(bytes)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(32, bytes.size); putInt(36, if (version == "041") 120 else 112); putInt(40, 0x12345678)
                if (version == "041") { putInt(112, bytes.size); putInt(116, 0) }
                putInt(56, descriptors.size); putInt(60, stringIds)
                putInt(64, descriptors.size); putInt(68, typeIds)
                putInt(96, descriptors.size); putInt(100, classDefs)
                descriptors.indices.forEach { index ->
                    putInt(stringIds + index * 4, data + positions[index])
                    putInt(typeIds + index * 4, index)
                    putInt(classDefs + index * 32, index)
                }
            }
            strings.toByteArray().copyInto(bytes, data)
        }
    }

    private fun expectIo(block: () -> Unit) {
        try { block(); fail("expected IOException") } catch (_: IOException) { }
    }

    companion object { private const val BASE = 0x100000L }
}
