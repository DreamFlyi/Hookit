package com.dreamfly.hookit.adapter.miuix

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.*

/**
 * Hookit icon set. HyperOS symbols come from miuix-icons; the few concepts HyperOS has no glyph
 * for (shield, code, chip, status rings) are 24 dp Material paths (Apache-2.0).
 */
object HIcons {
    val Home get() = MiuixIcons.Home
    val Presets get() = MiuixIcons.GridView
    val Apps get() = MiuixIcons.Layers
    val Settings get() = MiuixIcons.Settings
    val Back get() = MiuixIcons.Back
    val Forward get() = MiuixIcons.ChevronForward
    val Search get() = MiuixIcons.Search
    val Close get() = MiuixIcons.Close
    val Add get() = MiuixIcons.Add
    val Edit get() = MiuixIcons.Edit
    val Delete get() = MiuixIcons.Delete
    val Copy get() = MiuixIcons.Copy
    val Refresh get() = MiuixIcons.Refresh
    val Info get() = MiuixIcons.Info
    val Help get() = MiuixIcons.Help
    val Lock get() = MiuixIcons.Lock
    val Unlock get() = MiuixIcons.Unlock
    val Hide get() = MiuixIcons.Hide
    val Show get() = MiuixIcons.Show
    val More get() = MiuixIcons.More
    val Share get() = MiuixIcons.Share
    val Export get() = MiuixIcons.Download
    val Import get() = MiuixIcons.Import
    val History get() = MiuixIcons.Recent
    val Theme get() = MiuixIcons.Theme
    val File get() = MiuixIcons.File
    val Folder get() = MiuixIcons.Folder
    val Link get() = MiuixIcons.Link
    val Filter get() = MiuixIcons.Filter
    val Check get() = MiuixIcons.Ok
    val Report get() = MiuixIcons.Report
    val Pause get() = MiuixIcons.Pause
    val Play get() = MiuixIcons.Play
    val Update get() = MiuixIcons.Update
    val Tasks get() = MiuixIcons.Tasks
    val Notes get() = MiuixIcons.Notes
    val Tune get() = MiuixIcons.Tune
    val Scan get() = MiuixIcons.Scan
    val Reset get() = MiuixIcons.Reset
    val Blocklist get() = MiuixIcons.Blocklist
    val Device get() = MiuixIcons.Phone
    val Timer get() = MiuixIcons.Timer
    val Community get() = MiuixIcons.Community
    val Favorites get() = MiuixIcons.Favorites
    val ExpandMore get() = MiuixIcons.ExpandMore
    val ExpandLess get() = MiuixIcons.ExpandLess

    val Shield: ImageVector by lazy {
        material("Shield", "M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4zm0 10.99h7c-.53 4.12-3.28 7.79-7 8.94V12H5V6.3l7-3.11v8.8z")
    }
    val Code: ImageVector by lazy {
        material("Code", "M9.4 16.6L4.8 12l4.6-4.6L8 6l-6 6 6 6 1.4-1.4zm5.2 0l4.6-4.6-4.6-4.6L16 6l6 6-6 6-1.4-1.4z")
    }
    val Chip: ImageVector by lazy {
        material("Chip", "M15 9H9v6h6V9zm-2 4h-2v-2h2v2zm8-2V9h-2V7c0-1.1-.9-2-2-2h-2V3h-2v2h-2V3H9v2H7c-1.1 0-2 .9-2 2v2H3v2h2v2H3v2h2v2c0 1.1.9 2 2 2h2v2h2v-2h2v2h2v-2h2c1.1 0 2-.9 2-2v-2h2v-2h-2v-2h2zm-4 6H7V7h10v10z")
    }
    val CheckRing: ImageVector by lazy {
        material("CheckRing", "M16.59 7.58L10 14.17l-3.59-3.58L5 12l5 5 8-8zM12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z")
    }
    val AlertRing: ImageVector by lazy {
        material("AlertRing", "M11 15h2v2h-2zm0-8h2v6h-2zm.99-5C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z")
    }

    private fun material(name: String, path: String): ImageVector =
        ImageVector.Builder("Hookit.$name", 24.dp, 24.dp, 24f, 24f)
            .addPath(addPathNodes(path), fill = SolidColor(Color.Black))
            .build()
}
