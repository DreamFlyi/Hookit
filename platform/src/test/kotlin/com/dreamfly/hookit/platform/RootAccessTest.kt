package com.dreamfly.hookit.platform

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

class RootAccessTest {
    @Test fun uidOutputDeterminesAuthorization() {
        assertTrue(RootAccess.authorizationResult(0, "0\n", "", false).granted)
        assertTrue(RootAccess.authorizationResult(0, "uid=0(root) gid=0(root)", "", false).granted)
        for (output in listOf("1000", "uid=1000(shell)", "uid=01", "root", "")) {
            assertEquals(RootState.DENIED, RootAccess.authorizationResult(0, output, "", false).state)
        }
        assertEquals(RootState.DENIED, RootAccess.authorizationResult(1, "0", "denied", false).state)
    }

    @Test fun timeoutOverridesPartialRootOutput() {
        assertEquals(RootState.ERROR, RootAccess.authorizationResult(0, "0", "", true).state)
    }
    @Test fun automaticProbeReadsActualUidAndSeesRevokedAuthorization() {
        for ((output, code, expected) in listOf(Triple("0\n", 0, RootState.GRANTED),
            Triple("20000\n", 0, RootState.DENIED), Triple("0\n", 1, RootState.DENIED))) {
            val process = ProbeProcess(output, code)
            val status = RootAccess.checkAuthorization(500) { script, timeout ->
                assertEquals("id -u", script)
                RootAccess.Command(process, timeout)
            }
            assertEquals(expected, status.state)
            assertTrue(process.destroyed)
        }
    }
    @Test fun probeTimeoutClosesCommandAndDoesNotReportGranted() {
        val process = ProbeProcess("0\n", 0, exits = false)
        val status = RootAccess.checkAuthorization(500) { _, timeout -> RootAccess.Command(process, timeout) }
        assertEquals(RootState.ERROR, status.state)
        assertTrue(process.destroyed)
    }

    @Test fun cancellationAndCleanupTerminateTheProcessOnlyOnce() {
        val process = ProbeProcess("", 0)
        val command = RootAccess.Command(process, 60_000)
        try {
            command.cancel()
            command.cancel()
            command.close()
            command.close()
            assertEquals(1, process.destroyCalls)
        } finally { command.close() }
    }

    private class ProbeProcess(output: String, private val code: Int, private val exits: Boolean = true) : Process() {
        var destroyed = false
        var destroyCalls = 0
        private val stdout = ByteArrayInputStream(output.toByteArray())
        override fun getInputStream() = stdout
        override fun getErrorStream() = ByteArrayInputStream(ByteArray(0))
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun waitFor() = code
        override fun waitFor(timeout: Long, unit: TimeUnit) = exits
        override fun exitValue() = code
        override fun destroy() { destroyed = true; destroyCalls++ }
        override fun destroyForcibly(): Process { destroy(); return this }
    }
}
