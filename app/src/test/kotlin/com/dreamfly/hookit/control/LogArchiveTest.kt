package com.dreamfly.hookit.control

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.TimeZone
import java.util.zip.ZipInputStream

class LogArchiveTest {
    private fun readArchive(snapshot: LogSnapshot): Map<String, String> {
        val bytes = ByteArrayOutputStream().also {
            LogArchive.write(it, snapshot, "Hookit test\nAndroid test", TimeZone.getTimeZone("UTC"))
        }.toByteArray()
        return ZipInputStream(ByteArrayInputStream(bytes), Charsets.UTF_8).use { zip ->
            buildMap {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    put(entry.name, zip.readBytes().toString(Charsets.UTF_8))
                }
            }
        }
    }

    @Test fun exportsAllRetainedRowsWithUnicodeMultilineMessagesAndOriginalJson() {
        val logs = (0..1600).map { index ->
            LogEntry(index.toLong(), "ERROR", "适配", "example.app", "example.app:worker", "第${index}条\n第二行😀")
        }
        val raw = "{\"original\":\"中文\\n😀\"}\nmalformed original line\n"
        val archive = readArchive(LogSnapshot(logs, raw, unreadableLines = 1))
        assertEquals(setOf("environment.txt", "logs.jsonl", "runtime.txt"), archive.keys)
        assertEquals(raw, archive["logs.jsonl"])
        assertTrue(archive.getValue("runtime.txt").contains("第0条\n第二行😀"))
        assertTrue(archive.getValue("runtime.txt").contains("第1600条\n第二行😀"))
        assertTrue(archive.getValue("runtime.txt").contains("1970-01-01T00:00:00.000Z [ERROR] [适配] example.app (example.app:worker)"))
        assertTrue(archive.getValue("environment.txt").contains("Records: 1601\nUnreadable lines: 1"))
    }

    @Test fun emptyLogsStillProduceEnvironmentAndReadableExplanation() {
        val archive = readArchive(LogSnapshot(emptyList(), ""))
        assertEquals("", archive["logs.jsonl"])
        assertTrue(archive.getValue("runtime.txt").contains("暂无运行日志"))
        assertTrue(archive.getValue("environment.txt").contains("Records: 0"))
    }

    @Test fun failedOutputIsNotReportedAsSuccessfulArchive() {
        val failing = object : OutputStream() {
            override fun write(value: Int) { throw IOException("disk full") }
        }
        assertThrows(IOException::class.java) {
            LogArchive.write(failing, LogSnapshot(emptyList(), ""), "environment")
        }
    }
}
