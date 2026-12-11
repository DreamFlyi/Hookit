package com.dreamfly.hookit.core

import java.io.ByteArrayInputStream
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ExtensionPatchStoreTest {
    @Test fun cancellationDoesNotPublishAPartialPatchAndPreservesTheInterrupt() {
        val directory = Files.createTempDirectory("patch-cancel-test").toFile()
        val bytes = ByteArray(112).apply { "dex\n035\u0000".toByteArray().copyInto(this) }
        val source = object : ByteArrayInputStream(bytes) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, length).also { Thread.currentThread().interrupt() }
        }
        try {
            assertThrows(java.io.InterruptedIOException::class.java) { ExtensionPatchStore.import(directory, source) }
            assertTrue(Thread.currentThread().isInterrupted)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally { Thread.interrupted(); directory.deleteRecursively() }
    }

    @Test fun aSourceWithoutProgressFailsInsteadOfSpinningForever() {
        val directory = Files.createTempDirectory("patch-no-progress-test").toFile()
        val source = object : java.io.InputStream() {
            override fun read(): Int = error("bulk read expected")
            override fun read(buffer: ByteArray, offset: Int, length: Int) = 0
        }
        try {
            assertThrows(java.io.IOException::class.java) { ExtensionPatchStore.import(directory, source) }
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test fun importIsContentAddressedAndInvalidInputLeavesNoTemporaryFiles() {
        val directory = Files.createTempDirectory("patch-store-test").toFile()
        try {
            val bytes = ByteArray(112).apply { "dex\n035\u0000".toByteArray().copyInto(this) }
            val patch = ExtensionPatchStore.import(directory, ByteArrayInputStream(bytes))
            assertEquals(SnapshotCodec.sha256(bytes), patch.sha256)
            assertEquals(patch.sha256, ExtensionPatchStore.hash(patch.path))
            assertEquals(patch, ExtensionPatchStore.import(directory, ByteArrayInputStream(bytes)))
            assertEquals(1, directory.listFiles()!!.size)
            assertThrows(IllegalArgumentException::class.java) {
                ExtensionPatchStore.import(directory, ByteArrayInputStream("not a dex".toByteArray()))
            }
            assertEquals(1, directory.listFiles()!!.size)
            assertArrayEquals(bytes, directory.listFiles()!!.single().readBytes())
        } finally { directory.deleteRecursively() }
    }
    @Test fun patchBridgeRequiresCallerPackageEnabledProfileAndExplicitHashSelection() {
        val pkg = "com.example.fixture"
        val hash = "a".repeat(64)
        val patch = ExtensionPatch("${ExtensionPatchStore.PREFIX}$hash.dex", hash)
        val profile = AppProfile(pkg, enabled = true, enabledExtensions = setOf(CustomExtension.HOT_FIX),
            extensionSettings = ExtensionSettings(patches = listOf(patch)))
        assertTrue(ExtensionPatchStore.authorized(profile, setOf(pkg), pkg, hash))
        assertFalse(ExtensionPatchStore.authorized(profile, setOf("com.other.app"), pkg, hash))
        assertFalse(ExtensionPatchStore.authorized(profile.copy(enabled = false), setOf(pkg), pkg, hash))
        assertFalse(ExtensionPatchStore.authorized(profile.copy(extensionsEnabled = false), setOf(pkg), pkg, hash))
        assertFalse(ExtensionPatchStore.authorized(profile, setOf(pkg), pkg, "b".repeat(64)))
        assertFalse(ExtensionPatchStore.authorized(null, setOf(pkg), pkg, hash))
        assertNull(ExtensionPatchStore.hash("/arbitrary/path.dex"))
        assertNull(ExtensionPatchStore.hash("/@hookit/../../private.dex"))
        assertThrows(IllegalArgumentException::class.java) { patch.copy(sha256 = "b".repeat(64)).validate() }
    }
    @Test fun contentFiltersCoverEachOriginalFileAndJsonOptionIndependently() {
        val options = ExtensionContentOptions(jsonObjects = false, fileInput = false, fileDelete = false)
        assertFalse(options.allows("org.json.JSONObject", "put"))
        assertTrue(options.allows("org.json.JSONArray", "put"))
        assertFalse(options.allows("java.io.FileInputStream", "read"))
        assertTrue(options.allows("java.io.FileOutputStream", "write"))
        assertFalse(options.allows("java.io.File", "delete"))
        assertTrue(options.allows("java.io.File", "createNewFile"))
        val profile = AppProfile("com.example.fixture", extensionSettings = ExtensionSettings(content = options))
        assertEquals(options, ProfileCodec.decode(ProfileCodec.encode(profile)).extensionSettings.content)
    }
    @Test fun partialTailSkipsBrokenUtf8AndTruncatedFirstLineWithoutModifyingFiles() {
        val directory = Files.createTempDirectory("log-tail-test").toFile()
        try {
            BoundedLogFiles.append(directory, "中文第一条", 4096)
            BoundedLogFiles.append(directory, "中文第二条", 4096)
            val file = BoundedLogFiles.files(directory).single()
            val original = file.readBytes()
            val lines = BoundedLogFiles.recentLines(listOf(file), 20).toList()
            assertEquals(listOf("中文第二条"), lines)
            assertArrayEquals(original, file.readBytes())
        } finally { directory.deleteRecursively() }
    }
    @Test fun pruningOnlyDeletesUnreferencedManagedDexFiles() {
        val directory = Files.createTempDirectory("patch-prune-test").toFile()
        try {
            val first = "a".repeat(64); val second = "b".repeat(64)
            java.io.File(directory, "$first.dex").writeText("keep")
            java.io.File(directory, "$second.dex").writeText("remove")
            java.io.File(directory, "unrelated.txt").writeText("keep")
            assertEquals(1, ExtensionPatchStore.pruneUnused(directory, setOf("/@hookit/$first.dex")))
            assertEquals(setOf("$first.dex", "unrelated.txt"), directory.listFiles()!!.map { it.name }.toSet())
        } finally { directory.deleteRecursively() }
    }
    @Test fun hashOrArbitraryBytesCannotBeMisconfiguredAsACertificate() {
        assertThrows(IllegalArgumentException::class.java) {
            ExtensionSignature("com.example.fixture", "ab".repeat(32)).validate()
        }
    }
}
