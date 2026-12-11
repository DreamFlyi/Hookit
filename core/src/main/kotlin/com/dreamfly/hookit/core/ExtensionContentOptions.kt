package com.dreamfly.hookit.core

/** Independent switches mirror the original JSON/file monitor controls. */
data class ExtensionContentOptions(
    val jsonObjects: Boolean = true, val jsonArrays: Boolean = true,
    val fileCreate: Boolean = true, val fileDelete: Boolean = true,
    val fileInput: Boolean = true, val fileOutput: Boolean = true, val fileAssets: Boolean = true,
) {
    fun allows(owner: String, method: String): Boolean = when (owner) {
        "org.json.JSONObject" -> jsonObjects
        "org.json.JSONArray" -> jsonArrays
        "org.json.JSONTokener" -> jsonObjects || jsonArrays
        "java.io.FileInputStream" -> fileInput
        "java.io.FileOutputStream" -> fileOutput
        "android.content.res.AssetManager" -> fileAssets
        "java.io.File" -> when (method) {
            "createNewFile", "mkdir", "mkdirs" -> fileCreate
            "delete", "renameTo" -> fileDelete
            else -> true
        }
        else -> true
    }
}
