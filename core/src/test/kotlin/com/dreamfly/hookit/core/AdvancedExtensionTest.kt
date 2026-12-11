package com.dreamfly.hookit.core

import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class AdvancedExtensionTest {
    private val pkg = "com.example.fixture"
    @Test fun settingsRoundTripWithAllFeaturesAndIndependentEnablement() {
        val settings = ExtensionSettings(
            records = ExtensionRecordSettings(captureValues = true, stack = true, maxRecordKb = 256, maxCacheMb = 128, eventsPerSecond = 30),
            popupKeywords = listOf("更新", "广告"), popupIds = listOf("app:id/banner", "0x12345"),
            clipboardKeywords = listOf("token=[a-z]+"), clipboardRegex = true, filePreviewBytes = 65536,
            patches = listOf(ExtensionPatch("/data/user/0/$pkg/files/fixture.dex", "a".repeat(64))))
        val profile = AppProfile(pkg, enabled = true, enabledExtensions = CustomExtension.entries.toSet(),
            extensionsEnabled = false, extensionSettings = settings)
        assertEquals(profile, ProfileCodec.decode(ProfileCodec.encode(profile)))
        assertTrue(profile.activeExtensions.isEmpty())
        assertTrue(profile.copy(extensionsEnabled = true).hasEnabledFeatures)
    }
    @Test fun versionEightMigrationKeepsExtensionsAndUsesDefaultRecords() {
        val original = AppProfile(pkg, enabled = true, enabledExtensions = setOf(CustomExtension.CIPHER),
            extensionSettings = ExtensionSettings(records = ExtensionRecordSettings(captureValues = false)))
        val migrated = ProfileCodec.decode(ProfileCodec.encode(original, 8))
        // A v8 snapshot carries no record settings; the current default records details.
        assertTrue(migrated.extensionSettings.records.captureValues)
        assertEquals(setOf(CustomExtension.CIPHER), migrated.enabledExtensions)
        assertTrue(migrated.enabledExtensions.none { it.isControl })
    }
    @Test fun unlimitedLimitsStayValidAndTransportBounded() {
        val settings = ExtensionRecordSettings(maxRecordKb = 0, maxCacheMb = 0, eventsPerSecond = 0)
        settings.validate()
        assertTrue(settings.unlimitedRecord && settings.unlimitedCache && settings.unlimitedRate)
        assertEquals(ExtensionRecordSettings.TRANSPORT_MAX_CHARS, settings.maxChars)
        assertEquals(ExtensionRecordSettings.UNLIMITED_DISK_BYTES, settings.cacheBytes)
        var time = 0L
        val buffer = ExtensionRecordBuffer(settings) { time }
        val feature = CustomExtension.CIPHER
        repeat(200) { assertTrue(buffer.acquire(feature)); buffer.add(feature, "event $it") }
        assertEquals(120, buffer.drainBatch)
        assertTrue(buffer.drain().size <= 120)
        assertEquals(16 * 1024 / 3, ExtensionRecordSettings().maxChars)
    }
    @Test fun invalidSettingsFailAtTheSharedBoundary() {
        val invalid = listOf(
            ExtensionSettings(popupKeywords = listOf("")), ExtensionSettings(popupIds = listOf("x", "x")),
            ExtensionSettings(filePreviewBytes = -1), ExtensionSettings(filePreviewBytes = 65537),
            ExtensionSettings(records = ExtensionRecordSettings(maxRecordKb = 257)),
            ExtensionSettings(records = ExtensionRecordSettings(maxCacheMb = 129)),
            ExtensionSettings(records = ExtensionRecordSettings(eventsPerSecond = 31)),
            ExtensionSettings(clipboardKeywords = listOf("(?=x)"), clipboardRegex = true),
            ExtensionSettings(signatures = listOf(ExtensionSignature("invalid", "ab"))),
            ExtensionSettings(patches = listOf(ExtensionPatch("relative.dex", "a".repeat(64)))),
            ExtensionSettings(patches = listOf(ExtensionPatch("/fixture.dex", "invalid"))))
        invalid.forEach { settings -> assertThrows(settings.toString(), IllegalArgumentException::class.java) {
            AppProfile(pkg, extensionSettings = settings).validate()
        } }
    }
    @Test fun clipboardSupportsLiteralAndLinearTimeRegexAndEmptyMeansBlockAll() {
        assertTrue(ExtensionClipboardMatcher(ExtensionSettings()).matches("anything"))
        val literal = ExtensionClipboardMatcher(ExtensionSettings(clipboardKeywords = listOf("a+b")))
        assertTrue(literal.matches("prefix a+b")); assertFalse(literal.matches("aaab"))
        val regex = ExtensionClipboardMatcher(ExtensionSettings(clipboardKeywords = listOf("a+b"), clipboardRegex = true))
        assertTrue(regex.matches("aaab")); assertFalse(regex.matches("a+b"))
        val safe = ExtensionClipboardMatcher(ExtensionSettings(clipboardKeywords = listOf("(a+)+$"), clipboardRegex = true))
        assertFalse(safe.matches("a".repeat(100000) + "!"))
    }
    @Test fun byteRangesDoNotLeakOutsideTheRequestedSlice() {
        val format = ExtensionValueFormatter(ExtensionRecordSettings())
        val data = "SECRETpayloadHIDDEN".toByteArray()
        val text = format.bytes(data, 6, 7)
        assertTrue(text.contains("payload")); assertFalse(text.contains("SECRET")); assertFalse(text.contains("HIDDEN"))
        assertTrue(format.bytes(data, -1, 2).contains("invalid"))
        assertTrue(format.bytes(data, 1, Int.MAX_VALUE).contains("invalid"))
    }
    @Test fun formattingDoesNotAdvanceBuffersOrCallUnknownToString() {
        val settings = ExtensionRecordSettings(maxRecordKb = 1)
        val format = ExtensionValueFormatter(settings)
        val buffer = ByteBuffer.wrap("prefixVALUEsuffix".toByteArray()).apply { position(6); limit(11); mark() }
        assertTrue(format.value(buffer).contains("VALUE"))
        assertEquals(6, buffer.position()); assertEquals(11, buffer.limit()); buffer.reset()
        val opaque = object { override fun toString(): String = error("must not inspect") }
        assertTrue(format.value(opaque).startsWith("<"))
        val cyclic = arrayOfNulls<Any>(1); cyclic[0] = cyclic
        assertTrue(format.value(cyclic).contains("array"))
        assertTrue(format.bytes(ByteArray(1000000)).length <= settings.maxChars)
    }
    @Test fun recordsRespectSamplingReportOverflowAndCloseImmediately() {
        var time = 0L
        val buffer = ExtensionRecordBuffer(ExtensionRecordSettings(captureValues = true, eventsPerSecond = 1)) { time }
        val feature = CustomExtension.CIPHER
        assertTrue(buffer.acquire(feature)); buffer.add(feature, "first")
        assertFalse(buffer.acquire(feature))
        time += 1_000_000_000
        assertTrue(buffer.acquire(feature)); buffer.add(feature, "second")
        val records = buffer.drain()
        assertEquals(3, records.size); assertTrue(records.last().text.contains("省略 1 条"))
        buffer.close(); assertFalse(buffer.acquire(feature)); buffer.add(feature, "ignored")
        assertTrue(buffer.drain().isEmpty())
    }
    @Test fun statisticsOnlyModeStillAllowsBoundedControlNotices() {
        val buffer = ExtensionRecordBuffer(ExtensionRecordSettings(captureValues = false))
        assertFalse(buffer.acquire(CustomExtension.CIPHER))
        assertTrue(buffer.acquire(CustomExtension.BLOCK_SYSTEM_EXIT, content = false))
        buffer.add(CustomExtension.BLOCK_SYSTEM_EXIT, "fixed label")
        assertEquals("fixed label", buffer.drain().single().text)
    }
    @Test fun concurrentWritersCannotExceedQueueLimit() {
        val buffer = ExtensionRecordBuffer(ExtensionRecordSettings(captureValues = true))
        val pool = Executors.newFixedThreadPool(4)
        try { List(4) { pool.submit { repeat(300) { buffer.add(CustomExtension.JSON, "event") } } }.forEach { it.get() } }
        finally { pool.shutdownNow() }
        val result = buffer.drain(1000)
        assertEquals(256, result.count { it.text == "event" })
        assertTrue(result.last().text.contains("省略 944 条"))
    }
    @Test fun logRotationIsBoundedAndShrinkingTheBudgetPrunesOldData() {
        val directory = Files.createTempDirectory("extension-log-test").toFile()
        try {
            repeat(200) { BoundedLogFiles.append(directory, "中文-$it-" + "a".repeat(400), 16384) }
            assertTrue(BoundedLogFiles.files(directory).sumOf { it.length() } <= 16384)
            BoundedLogFiles.append(directory, "after shrink", 4096)
            assertTrue(BoundedLogFiles.files(directory).sumOf { it.length() } <= 4096)
            assertTrue(BoundedLogFiles.files(directory).last().readText().contains("after shrink"))
            assertThrows(IllegalArgumentException::class.java) { BoundedLogFiles.append(directory, "x".repeat(4000), 4096) }
        } finally { directory.deleteRecursively() }
    }
}
