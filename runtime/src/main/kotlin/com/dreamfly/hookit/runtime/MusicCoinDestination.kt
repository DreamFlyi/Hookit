package com.dreamfly.hookit.runtime

import android.net.Uri
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/** Called only from the My tab's gesture launcher. The launcher can also open unrelated destinations. */
internal object MusicCoinDestination {
    fun matches(link: String?, readUrl: (String) -> String? = ::readLaunchUrl): Boolean {
        // The host uses its default route when jumpScheme is empty or not a QQ Music deep link.
        if (link == null || !link.startsWith("qqmusic://qq.com/")) return false
        val route = parse(link) ?: return false
        if (route.rawPath != "/ui/openUrl") return false
        return parse(readUrl(link))?.let(::isCoinPage) == true
    }

    private fun readLaunchUrl(link: String): String? = runCatching {
        val params = Uri.parse(link).getQueryParameters("p").singleOrNull() ?: return null
        JSONObject(params).optString("url")
    }.getOrNull()

    private fun parse(value: String?): URI? = value?.takeIf { it.length in 1..8_192 }?.let {
        runCatching { URI(it) }.getOrNull()
    }

    private fun isCoinPage(uri: URI): Boolean {
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null || (uri.port != -1 && uri.port != 443)) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (host != "y.qq.com" && !host.endsWith(".y.qq.com")) return false
        val path = uri.path ?: return false
        if (path.split('/').any { it == "." || it == ".." }) return false
        return path.startsWith("/n3/coin_center/") || path.startsWith("/n3/client/pages/points_center/")
    }
}
