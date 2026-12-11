package com.dreamfly.hookit.runtime

/** A pathname view, not a new VMA layout: never delete, extend, merge, or invent an address range.
 * Executable rows take ART's JIT label so integrity scanners do not count them as anonymous code. */
internal object ProcMapsView {
    private val row = Regex("^([0-9a-fA-F]{1,16})-([0-9a-fA-F]{1,16})[ \\t]+([r-][w-][x-][ps])[ \\t]+([0-9a-fA-F]{1,16})[ \\t]+([0-9a-fA-F]{1,8}):([0-9a-fA-F]{1,8})[ \\t]+([0-9]{1,20})(?:[ \\t]+(.*))?$")

    private fun parse(line: String): MatchResult? {
        if (line.any { it == '\u0000' || it == '\r' || it == '\n' }) return null
        val match = row.matchEntire(line) ?: return null
        val start = match.groupValues[1].toULongOrNull(16) ?: return null
        val end = match.groupValues[2].toULongOrNull(16) ?: return null
        if (end <= start || match.groupValues[7].toULongOrNull() == null) return null
        return match
    }

    fun path(line: String): String? = parse(line)?.groupValues?.get(8)

    private val heapLabel = Regex("^\\[anon:dalvik-.* space.*]${'$'}")

    /** Residual scanners select ART spaces by name and flag unnamed code; observers get neutral
     * labels for both while every range and permission stays. */
    fun relabelHeap(line: String): String {
        val match = parse(line) ?: return line
        val groups = match.groups
        val path = groups[8]
        if (path == null || path.value.isEmpty()) {
            return if (groups[3]!!.value[2] == 'x') "$line [anon:dalvik-jit-code-cache]" else line
        }
        if (!heapLabel.matches(path.value)) return line
        return line.substring(0, path.range.first) + "[anon:dalvik-heap]"
    }

    fun redact(line: String, hidden: (String) -> Boolean): String {
        val match = parse(line) ?: return line
        if (!hidden(match.groupValues[8])) return line
        // Anonymous rows cannot retain the removed file's device, inode, or file offset.
        // Preserve permissions and every original range, including real gaps between ranges.
        val groups = match.groupValues
        val label = if (groups[3][2] == 'x') " [anon:dalvik-jit-code-cache]" else ""
        return "${groups[1]}-${groups[2]} ${groups[3]} ${"0".repeat(groups[4].length)} 00:00 0$label"
    }
}
