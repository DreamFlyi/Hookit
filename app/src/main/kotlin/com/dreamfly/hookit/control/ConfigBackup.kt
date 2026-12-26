package com.dreamfly.hookit.control

import android.content.SharedPreferences
import com.dreamfly.hookit.adapter.miuix.AccentColor
import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.AppStealth
import com.dreamfly.hookit.core.AdaptationPolicy
import com.dreamfly.hookit.core.ExtensionPatchStore
import com.dreamfly.hookit.core.GlobalStealthCodec
import com.dreamfly.hookit.core.GlobalStealthSettings
import com.dreamfly.hookit.core.HardeningMarks
import com.dreamfly.hookit.core.ProfileCodec
import com.dreamfly.hookit.core.PresetCatalog
import com.dreamfly.hookit.core.PatchInspector
import com.dreamfly.hookit.core.SnapshotCodec
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** A validated backup of user configuration. Logs, runtime dumps and device grants are omitted. */
internal data class ConfigBackupDocument(
    val createdAt: Long,
    val profiles: Map<String, AppProfile>,
    val globalStealth: GlobalStealthSettings?,
    val settings: Map<String, Any>,
    val patches: List<PatchAsset>,
) {
    val profileCount get() = profiles.size
    val externalPatchCount get() = profiles.values.sumOf { p ->
        p.extensionSettings.patches.count { !it.path.startsWith(ExtensionPatchStore.PREFIX) }
    }
}

internal data class PatchAsset(val packageName: String, val sha256: String, val bytes: Long) {
    val entryName get() = "patches/$packageName/$sha256.dex"
}

/** Staged, validated archive data. Patch bytes live in cache until import is confirmed or cancelled. */
internal data class StagedConfigBackup(val document: ConfigBackupDocument, val directory: File) {
    fun dispose() { ConfigBackupCodec.dispose(directory) }
}

internal data class RestoredConfiguration(val profiles: Map<String, AppProfile>, val globalStealth: GlobalStealthSettings)

/** Versioned ZIP envelope with checksummed JSON metadata and content-addressed DEX assets. */
internal object ConfigBackupCodec {
    private const val FORMAT = "HookitConfigBackup"
    private const val VERSION = 1
    private const val MAX_ARCHIVE_BYTES = 320L * 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 32 * 1024 * 1024
    private const val MAX_PATCH_BYTES = 256L * 1024 * 1024
    private const val MAX_PROFILES = 1024
    private const val MAX_PATCH_ASSETS = 4096
    private const val GLOBAL_KEY = "global-stealth"
    private const val PROMPT_PREFIX = "host-adaptation-suppressed:"
    private const val ACCENT_KEY = "manager-accent-rgb"
    private val settingKeys = listOf(
        "appearance", "exportDump", "reduceMotion", "liquidGlass", "floatingBar", "predictiveBack", ACCENT_KEY,
    )
    private val activeStagingDirectories = mutableSetOf<String>()

    /** Streams the archive and each private DEX file. A broken/missing patch fails the export. */
    fun write(output: OutputStream, prefs: SharedPreferences, filesDir: File) {
        val document = createDocument(prefs, filesDir)
        val manifest = encode(document)
        ZipOutputStream(BufferedOutputStream(output)).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest)
            zip.closeEntry()
            var copied = 0L
            document.patches.forEach { asset ->
                val file = patchFile(filesDir, asset.packageName, asset.sha256)
                zip.putNextEntry(ZipEntry(asset.entryName).apply { size = asset.bytes })
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                var count = 0L
                file.inputStream().buffered().use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        require(read > 0) { "补丁文件读取没有进展：${asset.packageName}" }
                        count += read
                        copied += read
                        require(count <= ExtensionPatchStore.MAX_BYTES && copied <= MAX_PATCH_BYTES) {
                            "补丁备份超过大小限制"
                        }
                        digest.update(buffer, 0, read)
                        zip.write(buffer, 0, read)
                    }
                }
                require(count == asset.bytes && digest.hexDigest() == asset.sha256) {
                    "补丁文件在备份时发生变化或校验失败：${asset.packageName}"
                }
                zip.closeEntry()
            }
            zip.finish()
        }
    }

    /** Reads one ZIP entry at a time and validates every patch into an isolated cache directory. */
    fun stage(input: InputStream, cacheDir: File): StagedConfigBackup {
        val stagingRoot = File(cacheDir, "config-backup-restore")
        check(stagingRoot.isDirectory || stagingRoot.mkdirs()) { "无法创建还原暂存目录" }
        val staging = synchronized(activeStagingDirectories) {
            stagingRoot.listFiles().orEmpty().forEach { previous ->
                if (runCatching { previous.canonicalPath }.getOrNull() !in activeStagingDirectories)
                    runCatching { previous.deleteRecursively() }
            }
            File(stagingRoot, UUID.randomUUID().toString()).also {
                check(it.mkdir()) { "无法创建还原暂存目录" }
                activeStagingDirectories += it.canonicalPath
            }
        }
        try {
            ZipInputStream(BufferedInputStream(BoundedInputStream(input, MAX_ARCHIVE_BYTES))).use { zip ->
                val first = zip.nextEntry ?: error("备份 ZIP 内容为空")
                require(first.name == "manifest.json" && !first.isDirectory) { "备份清单缺失或顺序无效" }
                val manifest = readEntry(zip, MAX_MANIFEST_BYTES.toLong())
                zip.closeEntry()
                val document = decode(manifest)
                val expected = document.patches.associateBy(PatchAsset::entryName)
                require(expected.size == document.patches.size) { "备份中的补丁条目重复" }
                val seen = mutableSetOf<String>()
                var total = 0L
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(!entry.isDirectory) { "备份包含不支持的目录项" }
                    val asset = expected[entry.name] ?: error("备份包含未声明的文件：${entry.name.take(100)}")
                    require(seen.add(entry.name)) { "备份中的补丁条目重复" }
                    val directory = File(staging, "extension-patches/${asset.packageName}")
                    check(directory.isDirectory || directory.mkdirs()) { "无法暂存应用补丁" }
                    val patch = ExtensionPatchStore.import(directory, zip)
                    require(patch.sha256 == asset.sha256 && patch.path == "${ExtensionPatchStore.PREFIX}${asset.sha256}.dex") {
                        "补丁内容校验失败：${asset.packageName}"
                    }
                    val stagedFile = patchFile(staging, asset.packageName, asset.sha256)
                    require(stagedFile.length() == asset.bytes) { "补丁大小与清单不一致：${asset.packageName}" }
                    val inspected = stagedFile.inputStream().use { PatchInspector.inspect(it) }
                    require(inspected.format == "DEX" && inspected.sha256 == asset.sha256 && inspected.entries.size == 1) {
                        "DEX 补丁结构校验失败：${asset.packageName}"
                    }
                    total += asset.bytes
                    require(total <= MAX_PATCH_BYTES) { "补丁备份超过大小限制" }
                    zip.closeEntry()
                }
                require(seen == expected.keys) { "备份缺少一个或多个已配置的 DEX 补丁" }
                return StagedConfigBackup(document, staging)
            }
        } catch (error: Exception) {
            dispose(staging)
            throw error
        }
    }

    fun dispose(directory: File) {
        synchronized(activeStagingDirectories) {
            activeStagingDirectories.remove(runCatching { directory.canonicalPath }.getOrDefault(directory.absolutePath))
            runCatching { directory.deleteRecursively() }
        }
    }

    /** Install assets atomically, then commit the related preferences in one SharedPreferences edit. */
    fun restore(store: LocalStore, staged: StagedConfigBackup, filesDir: File): RestoredConfiguration {
        validate(staged.document)
        staged.document.patches.forEach { asset ->
            val source = patchFile(staged.directory, asset.packageName, asset.sha256)
            require(source.isFile && source.length() == asset.bytes) { "还原暂存中的补丁已丢失" }
            val destination = File(filesDir, "extension-patches/${asset.packageName}")
            val imported = source.inputStream().use { ExtensionPatchStore.import(destination, it) }
            require(imported.sha256 == asset.sha256) { "补丁安装校验失败：${asset.packageName}" }
        }
        val profiles = staged.document.profiles.toMutableMap()
        val migratedFeatures = profiles.values.flatMap { it.stealth.features }.toSet()
        val migratedPackages = profiles.values.filter { it.stealth.features.isNotEmpty() }.map { it.packageName }.toSet()
        val currentGlobal = staged.document.globalStealth ?: GlobalStealthSettings()
        val global = currentGlobal.copy(
            features = currentGlobal.features + migratedFeatures,
            hiddenPackages = currentGlobal.hiddenPackages - HardeningMarks.hiddenByDefault.toSet(),
            blacklist = if (currentGlobal.allApps) currentGlobal.blacklist else currentGlobal.blacklist + migratedPackages,
        )
        profiles.keys.toList().forEach { pkg ->
            val profile = profiles[pkg] ?: return@forEach
            if (profile.stealth.features.isNotEmpty()) profiles[pkg] = profile.copy(stealth = AppStealth())
        }
        PresetCatalog.entries.forEach { preset ->
            val old = profiles[preset.packageName]
            val next = (old?.let(PresetCatalog::merge)
                ?: PresetCatalog.defaults(preset.packageName) ?: return@forEach).let(AdaptationPolicy::forced)
            if (next != old) profiles[preset.packageName] = next
        }
        val normalized = staged.document.copy(profiles = profiles, globalStealth = global)
        return restorePreferences(store, normalized)
    }

    private fun createDocument(prefs: SharedPreferences, filesDir: File): ConfigBackupDocument {
        val values = synchronized(prefs) { prefs.all }
        val profiles = decodeStoredProfiles(values)
        val rawGlobal = values[GLOBAL_KEY]
        require(rawGlobal == null || rawGlobal is String) { "全局隐蔽性配置格式无效，无法备份" }
        val global = rawGlobal?.let(GlobalStealthCodec::decode)
        global?.validate()
        val settings = linkedMapOf<String, Any>()
        values["appearance"]?.let { value ->
            if (value is String && value in setOf("SYSTEM", "LIGHT", "DARK")) settings["appearance"] = value
        }
        settingKeys.filter { it != "appearance" }.forEach { key ->
            when (val value = values[key]) {
                is Boolean -> settings[key] = value
                is Int -> if (key != ACCENT_KEY || AccentColor.valid(value)) settings[key] = value
            }
        }
        values.entries.asSequence()
            .filter { (key, value) -> key.startsWith(PROMPT_PREFIX) && value == "1" }
            .map { it.key }
            .filter { it.removePrefix(PROMPT_PREFIX).matches(GlobalStealthSettings.PACKAGE_NAME) }
            .sorted()
            .forEach { settings[it] = "1" }

        val refs = profiles.values.flatMap { profile -> profile.extensionSettings.patches.mapNotNull { patch ->
            val hash = ExtensionPatchStore.hash(patch.path) ?: return@mapNotNull null
            require(hash == patch.sha256) { "补丁标识与校验值不一致：${profile.packageName}" }
            profile.packageName to hash
        } }.toSet()
        require(refs.size <= MAX_PATCH_ASSETS) { "配置中的 DEX 补丁数量超出备份限制" }
        var total = 0L
        val assets = refs.map { (pkg, hash) ->
            val file = patchFile(filesDir, pkg, hash)
            require(file.isFile) { "应用 $pkg 引用了缺失的 DEX 补丁 $hash，请先重新导入或移除该配置" }
            val report = file.inputStream().use { PatchInspector.inspect(it) }
            require(report.format == "DEX" && report.sha256 == hash && report.entries.size == 1 &&
                report.entries.single().size <= ExtensionPatchStore.MAX_BYTES.toLong()) {
                "应用 $pkg 的 DEX 补丁 $hash 校验失败，请重新导入或移除该配置"
            }
            val bytes = report.entries.single().size
            total += bytes
            require(total <= MAX_PATCH_BYTES) { "DEX 补丁总量超过备份限制" }
            PatchAsset(pkg, hash, bytes)
        }.sortedWith(compareBy(PatchAsset::packageName, PatchAsset::sha256))
        return ConfigBackupDocument(System.currentTimeMillis(), profiles, global, settings, assets)
    }

    private fun encode(document: ConfigBackupDocument): ByteArray {
        validate(document)
        val root = JSONObject().put("format", FORMAT).put("version", VERSION)
            .put("payload", payload(document)).put("sha256", checksum(document))
        val bytes = root.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_MANIFEST_BYTES) { "备份清单超过大小限制" }
        return bytes
    }

    private fun decode(bytes: ByteArray): ConfigBackupDocument {
        require(bytes.size in 2..MAX_MANIFEST_BYTES) { "备份清单大小无效" }
        val root = JSONObject(bytes.toString(Charsets.UTF_8))
        require(root.optString("format") == FORMAT) { "这不是 Hookit 配置备份" }
        require(root.optInt("version", -1) == VERSION) { "备份版本不受支持" }
        val payload = root.optJSONObject("payload") ?: error("备份内容缺失")
        val createdAt = payload.optLong("createdAt", -1)
        require(createdAt > 0) { "备份时间无效" }
        val rawProfiles = payload.optJSONObject("profiles") ?: error("应用配置缺失")
        require(rawProfiles.length() <= MAX_PROFILES) { "备份中的应用数量超出限制" }
        val profiles = linkedMapOf<String, AppProfile>()
        val keys = rawProfiles.keys()
        while (keys.hasNext()) {
            val pkg = keys.next()
            val encoded = rawProfiles.optString(pkg, "")
            require(encoded.isNotEmpty()) { "应用配置无效：$pkg" }
            val profile = ProfileCodec.decode(encoded)
            require(profile.packageName == pkg) { "应用配置包名不匹配：$pkg" }
            profiles[pkg] = profile
        }
        val globalEncoded = payload.optString("globalStealth", "").takeIf(String::isNotEmpty)
        val global = globalEncoded?.let(GlobalStealthCodec::decode)
        global?.validate()
        val rawSettings = payload.optJSONObject("settings") ?: error("界面设置缺失")
        val settings = decodeSettings(rawSettings)
        val rawPatches = payload.optJSONArray("patches") ?: error("补丁清单缺失")
        require(rawPatches.length() <= MAX_PATCH_ASSETS) { "补丁条目数量超出限制" }
        val patches = List(rawPatches.length()) { index ->
            val item = rawPatches.optJSONObject(index) ?: error("补丁清单条目无效")
            PatchAsset(item.getString("package"), item.getString("sha256"), item.getLong("bytes"))
        }
        val document = ConfigBackupDocument(createdAt, profiles, global, settings, patches)
        val expected = root.optString("sha256")
        require(expected.matches(Regex("[0-9a-f]{64}")) && expected == checksum(document)) {
            "备份校验失败，文件可能已损坏"
        }
        validate(document)
        return document
    }

    private fun payload(document: ConfigBackupDocument) = JSONObject().apply {
        put("createdAt", document.createdAt)
        val apps = JSONObject()
        document.profiles.toSortedMap().forEach { (pkg, profile) -> apps.put(pkg, ProfileCodec.encode(profile)) }
        put("profiles", apps)
        put("globalStealth", document.globalStealth?.let(GlobalStealthCodec::encode) ?: "")
        val values = JSONObject()
        document.settings.toSortedMap().forEach { (key, value) -> values.put(key, value) }
        put("settings", values)
        val assets = JSONArray()
        document.patches.sortedWith(compareBy(PatchAsset::packageName, PatchAsset::sha256)).forEach { asset ->
            assets.put(JSONObject().put("package", asset.packageName).put("sha256", asset.sha256).put("bytes", asset.bytes))
        }
        put("patches", assets)
    }

    private fun checksum(document: ConfigBackupDocument): String =
        SnapshotCodec.sha256(payload(document).toString().toByteArray(Charsets.UTF_8))

    private fun validate(document: ConfigBackupDocument) {
        require(document.createdAt > 0 && document.profiles.size <= MAX_PROFILES)
        document.profiles.forEach { (pkg, profile) ->
            profile.validate()
            require(profile.packageName == pkg)
        }
        document.globalStealth?.validate()
        document.settings.forEach { (key, value) ->
            if (key.startsWith(PROMPT_PREFIX)) {
                require(value == "1" && key.removePrefix(PROMPT_PREFIX).matches(GlobalStealthSettings.PACKAGE_NAME))
            } else when (key) {
                "appearance" -> require(value in setOf("SYSTEM", "LIGHT", "DARK"))
                ACCENT_KEY -> require(value is Int && AccentColor.valid(value))
                "exportDump", "reduceMotion", "liquidGlass", "floatingBar", "predictiveBack" -> require(value is Boolean)
                else -> error("备份包含未知设置：$key")
            }
        }
        val refs = document.profiles.values.flatMap { profile -> profile.extensionSettings.patches.mapNotNull { patch ->
            if (!patch.path.startsWith(ExtensionPatchStore.PREFIX)) return@mapNotNull null
            val hash = ExtensionPatchStore.hash(patch.path) ?: error("应用补丁路径无效：${profile.packageName}")
            require(hash == patch.sha256) { "应用补丁校验值不匹配：${profile.packageName}" }
            profile.packageName to hash
        } }.toSet()
        val assets = document.patches.map { asset ->
            require(asset.packageName.matches(GlobalStealthSettings.PACKAGE_NAME))
            require(asset.sha256.matches(Regex("[0-9a-f]{64}")))
            require(asset.bytes in 112..ExtensionPatchStore.MAX_BYTES.toLong())
            asset.packageName to asset.sha256
        }
        require(assets.distinct().size == assets.size && assets.toSet() == refs) {
            "补丁清单与应用配置不一致"
        }
        require(document.patches.sumOf(PatchAsset::bytes) <= MAX_PATCH_BYTES) { "DEX 补丁总量超过备份限制" }
    }

    private fun decodeSettings(raw: JSONObject): Map<String, Any> {
        val result = linkedMapOf<String, Any>()
        val keys = raw.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = raw.get(key)
            if (key.startsWith(PROMPT_PREFIX)) {
                require(value == "1" && key.removePrefix(PROMPT_PREFIX).matches(GlobalStealthSettings.PACKAGE_NAME))
                result[key] = "1"
            } else when (key) {
                "appearance" -> result[key] = (value as? String)?.takeIf { it in setOf("SYSTEM", "LIGHT", "DARK") }
                    ?: error("外观设置无效")
                ACCENT_KEY -> result[key] = (value as? Int)?.takeIf(AccentColor::valid) ?: error("主题色设置无效")
                "exportDump", "reduceMotion", "liquidGlass", "floatingBar", "predictiveBack" ->
                    result[key] = value as? Boolean ?: error("界面设置无效：$key")
                else -> error("备份包含未知设置：$key")
            }
        }
        return result
    }

    private fun restorePreferences(store: LocalStore, document: ConfigBackupDocument): RestoredConfiguration {
        val prefs = store.prefs
        synchronized(prefs) {
            val before = prefs.all
            val oldProfiles = before.keys.filter { it.startsWith("profile:") }
            val oldPrompts = before.keys.filter { it.startsWith(PROMPT_PREFIX) }
            val affected = (oldProfiles + document.profiles.keys.map { "profile:$it" } + oldPrompts +
                document.settings.keys + settingKeys + listOf(GLOBAL_KEY, "lastGeneration", "presetRevision") +
                oldProfiles.map { "synced:${it.removePrefix("profile:")}" } +
                document.profiles.keys.map { "synced:$it" }).toSet()
            val previous = affected.associateWith { before[it] }
            val editor = prefs.edit()
            oldProfiles.forEach(editor::remove)
            oldPrompts.forEach(editor::remove)
            settingKeys.forEach(editor::remove)
            document.settings.keys.filter { it.startsWith(PROMPT_PREFIX) }.forEach(editor::remove)
            editor.remove(GLOBAL_KEY)

            var generation = maxOf(System.currentTimeMillis(), before["lastGeneration"] as? Long ?: 0L)
            val restored = linkedMapOf<String, AppProfile>()
            document.profiles.toSortedMap().forEach { (pkg, profile) ->
                generation = nextProfileRevision(generation, generation, profile.revision)
                val fresh = profile.copy(revision = generation).also(AppProfile::validate)
                restored[pkg] = fresh
                editor.putString("profile:$pkg", ProfileCodec.encode(fresh))
            }
            document.globalStealth?.let { editor.putString(GLOBAL_KEY, GlobalStealthCodec.encode(it)) }
            document.settings.forEach { (key, value) -> put(editor, key, value) }
            editor.putLong("lastGeneration", generation)
            editor.putInt("presetRevision", PresetCatalog.REVISION)
            (oldProfiles.map { it.removePrefix("profile:") } + restored.keys).distinct().forEach { pkg ->
                editor.remove("synced:$pkg")
            }
            if (runCatching { editor.commit() }.getOrDefault(false))
                return RestoredConfiguration(restored, requireNotNull(document.globalStealth))

            val rollback = prefs.edit()
            previous.forEach { (key, value) -> if (value == null) rollback.remove(key) else put(rollback, key, value) }
            val rolledBack = runCatching { rollback.commit() }.getOrDefault(false)
            throw IllegalStateException(if (rolledBack) "还原写入失败，已保留原配置" else "还原写入失败，原配置回滚状态未知")
        }
    }

    private fun put(editor: SharedPreferences.Editor, key: String, value: Any) {
        when (value) {
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            else -> error("设置值类型不受支持：$key")
        }
    }

    private fun readEntry(input: InputStream, limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(count > 0 && out.size().toLong() + count <= limit) { "备份清单超过大小限制" }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun patchFile(root: File, pkg: String, hash: String): File {
        require(pkg.matches(GlobalStealthSettings.PACKAGE_NAME) && hash.matches(Regex("[0-9a-f]{64}"))) {
            "补丁路径无效"
        }
        val parent = File(root, "extension-patches/$pkg")
        val file = File(parent, "$hash.dex")
        require(file.canonicalFile.parentFile == parent.canonicalFile) { "补丁路径越界" }
        return file
    }

    private fun java.security.MessageDigest.hexDigest() = digest().joinToString("") { "%02x".format(it.toInt() and 255) }

    private class BoundedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var count = 0L
        private fun account(amount: Int) {
            if (amount > 0) {
                count += amount
                require(count <= limit) { "备份文件超过读取上限" }
            }
        }
        override fun read(): Int = super.read().also { if (it >= 0) account(1) }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, length).also(::account)
    }
}
