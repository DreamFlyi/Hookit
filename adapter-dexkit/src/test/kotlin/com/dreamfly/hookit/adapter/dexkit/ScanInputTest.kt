package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.AppRule
import com.dreamfly.hookit.core.MethodQuery
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ScanInputTest {
    private val rules = listOf(AppRule("scan", "扫描", query = MethodQuery("example.Target", "run")))

    @Test fun resourceOnlyApksAndIncompatibleDexAreReportedBeforeEnteringNativeCode() {
        val apk = File.createTempFile("scan-resources", ".apk")
        val dex = File.createTempFile("scan-malformed", ".dex")
        try {
            ZipOutputStream(apk.outputStream()).use { output ->
                output.putNextEntry(ZipEntry("res/raw/sample.txt"))
                output.write(0)
                output.closeEntry()
            }
            val error = assertThrows(IllegalArgumentException::class.java) {
                DexScanner.locateRules(listOf(apk.absolutePath, dex.absolutePath), rules)
            }
            assertEquals("扫描来源中没有 DexKit 支持的 DEX", error.message)
        } finally {
            apk.delete()
            dex.delete()
        }
    }

    @Test fun unreadableArchivesIdentifyTheInput() {
        val apk = File.createTempFile("scan-invalid-archive", ".apk")
        try {
            val error = assertThrows(IOException::class.java) {
                DexScanner.locateRules(listOf(apk.absolutePath), rules)
            }
            assertEquals("无法读取 APK 扫描来源：${apk.name}", error.message)
        } finally { apk.delete() }
    }

    @Test fun malformedAndCompactApkEntriesAreRejectedBeforeLoadingTheNativeParser() {
        val apk = File.createTempFile("scan-malformed-dex", ".apk")
        try {
            val compact = ByteArray(112).apply { "cdex001\u0000".toByteArray().copyInto(this) }
            val truncated = ByteArray(112).apply {
                "dex\n039\u0000".toByteArray().copyInto(this)
                ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(32, 128); putInt(36, 112); putInt(40, 0x12345678)
                }
            }
            ZipOutputStream(apk.outputStream()).use { output ->
                for ((index, bytes) in listOf(compact, truncated, byteArrayOf(1, 2, 3)).withIndex()) {
                    output.putNextEntry(ZipEntry(if (index == 0) "classes.dex" else "classes${index + 1}.dex"))
                    output.write(bytes)
                    output.closeEntry()
                }
            }
            val error = assertThrows(IllegalArgumentException::class.java) {
                DexScanner.locateRules(listOf(apk.absolutePath), rules)
            }
            assertEquals("扫描来源中没有 DexKit 支持的 DEX", error.message)
        } finally { apk.delete() }
    }

    @Test fun onlyCanonicalApkDexEntryNamesAreScanned() {
        val apk = File.createTempFile("scan-nonstandard-dex", ".apk")
        try {
            val image = ByteArray(128).apply {
                "dex\n039\u0000".toByteArray().copyInto(this)
                ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(32, size); putInt(36, 112); putInt(40, 0x12345678)
                }
            }
            ZipOutputStream(apk.outputStream()).use { output ->
                for (name in listOf("classes0.dex", "classes1.dex", "classes02.dex", "assets/classes.dex", "nested/classes2.dex")) {
                    output.putNextEntry(ZipEntry(name))
                    output.write(image)
                    output.closeEntry()
                }
            }
            val error = assertThrows(IllegalArgumentException::class.java) {
                DexScanner.locateRules(listOf(apk.absolutePath), rules)
            }
            assertEquals("扫描来源中没有 DexKit 支持的 DEX", error.message)
        } finally { apk.delete() }
    }

    @Test fun standaloneDex041IncludesItsContainerFieldsButMultiImageContainersStayRejected() {
        val file = File.createTempFile("scan-input-041", ".dex")
        try {
            val bytes = ByteArray(120)
            "dex\n041\u0000".toByteArray().copyInto(bytes)
            val view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            view.putInt(32, 120); view.putInt(36, 120); view.putInt(40, 0x12345678)
            view.putInt(112, 120); view.putInt(116, 0)
            file.writeBytes(bytes)
            assertTrue(DexScanner.scanCompatible(file))

            file.writeBytes(bytes.copyOf(112))
            assertFalse(DexScanner.scanCompatible(file))
            view.putInt(112, 240)
            file.writeBytes(bytes)
            assertFalse(DexScanner.scanCompatible(file))
            view.putInt(112, 120); view.putInt(116, 120)
            file.writeBytes(bytes)
            assertFalse(DexScanner.scanCompatible(file))
        } finally { file.delete() }
    }

    @Test fun malformedAndCompactImagesAreExportOnly() {
        val file = File.createTempFile("scan-input", ".dex")
        try {
            val bytes = ByteArray(112)
            "dex\n039\u0000".toByteArray().copyInto(bytes)
            val view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            view.putInt(32, 112); view.putInt(36, 112); view.putInt(40, 0x12345678)
            file.writeBytes(bytes)
            assertTrue(DexScanner.scanCompatible(file))
            file.appendBytes(byteArrayOf(0))
            assertFalse(DexScanner.scanCompatible(file))
            view.putInt(36, 0)
            file.writeBytes(bytes)
            assertFalse(DexScanner.scanCompatible(file))
            "cdex001\u0000".toByteArray().copyInto(bytes)
            file.writeBytes(bytes)
            assertFalse(DexScanner.scanCompatible(file))
            file.writeBytes(ByteArray(40))
            assertFalse(DexScanner.scanCompatible(file))
        } finally { file.delete() }
    }
}
