package com.dreamfly.hookit.control

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import com.dreamfly.hookit.core.ExtensionPatchStore
import java.io.File
import java.io.FileNotFoundException

/** Read-only, UID- and active-profile-authorized bridge; never exposes a directory or arbitrary path. */
class ExtensionPatchProvider : ContentProvider() {
    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("只允许读取补丁")
        val ctx = requireNotNull(context)
        val parts = uri.pathSegments
        if (parts.size != 2 || !parts[1].matches(Regex("[0-9a-f]{64}"))) throw FileNotFoundException("补丁标识无效")
        val pkg = parts[0]; val hash = parts[1]
        val callers = ctx.packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty().toSet()
        val profile = if (pkg in callers) runCatching { LocalStore(ctx).profile(pkg) }.getOrNull() else null
        if (!ExtensionPatchStore.authorized(profile, callers, pkg, hash)) throw SecurityException("补丁未向此应用启用")
        val file = File(File(ctx.filesDir, "extension-patches/$pkg"), "$hash.dex")
        if (!file.isFile) throw FileNotFoundException("补丁文件已丢失，请在 Hookit 重新导入")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri) = "application/octet-stream"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
