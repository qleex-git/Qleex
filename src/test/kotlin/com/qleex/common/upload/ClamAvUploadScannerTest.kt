package com.qleex.common.upload

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.DataInputStream
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The INSTREAM framing is written by hand, so it is worth proving against a socket rather than
 * trusting the prose: a wrong length prefix does not fail loudly — clamd simply waits, the read times
 * out, and every upload turns into "проверка недоступна", which with fail-closed on means nobody can
 * import anything. A fake clamd here reads the frames back and checks the bytes survived exactly.
 */
class ClamAvUploadScannerTest {

    private var server: ServerSocket? = null

    @AfterEach
    fun stop() {
        server?.close()
    }

    /** Minimal clamd: reads one INSTREAM conversation, records the payload, answers [reply]. */
    private fun fakeClamd(reply: String, received: MutableList<Byte>? = null, ready: CountDownLatch): Int {
        val socket = ServerSocket(0)
        server = socket
        thread(isDaemon = true) {
            ready.countDown()
            runCatching {
                socket.accept().use { conn ->
                    val input = DataInputStream(conn.getInputStream())
                    // Real clamd expects "zINSTREAM\0" — the NUL is part of the contract, not padding.
                    val command = StringBuilder()
                    while (true) {
                        val b = input.read()
                        if (b == -1 || b == 0) break
                        command.append(b.toChar())
                    }
                    check(command.toString() == "INSTREAM" || command.toString() == "zINSTREAM") {
                        "unexpected command: $command"
                    }
                    while (true) {
                        val len = input.readInt()
                        if (len == 0) break
                        val chunk = ByteArray(len)
                        input.readFully(chunk)
                        received?.addAll(chunk.toList())
                    }
                    conn.getOutputStream().write("$reply\u0000".toByteArray(Charsets.US_ASCII))
                    conn.getOutputStream().flush()
                }
            }
        }
        return socket.localPort
    }

    private fun scanner(port: Int) = ClamAvUploadScanner(
        UploadScanProperties(enabled = true, host = "127.0.0.1", port = port, timeout = Duration.ofSeconds(5)),
        SimpleMeterRegistry(),
    )

    @Test
    fun `sends the payload intact across chunk boundaries and reads a clean verdict`() {
        val ready = CountDownLatch(1)
        val received = mutableListOf<Byte>()
        // Deliberately larger than one 2048-byte chunk — off-by-one framing survives a small payload.
        val payload = ByteArray(5000) { (it % 251).toByte() }
        val port = fakeClamd("stream: OK", received, ready)
        ready.await(5, TimeUnit.SECONDS)

        val verdict = scanner(port).scan(payload, "test")

        assertEquals(ScanVerdict.Clean, verdict)
        assertArrayEquals(payload, received.toByteArray())
    }

    @Test
    fun `reads the signature name out of a FOUND reply`() {
        val ready = CountDownLatch(1)
        val port = fakeClamd("stream: Eicar-Test-Signature FOUND", null, ready)
        ready.await(5, TimeUnit.SECONDS)

        val verdict = scanner(port).scan(ByteArray(8), "test")

        assertEquals(ScanVerdict.Infected("Eicar-Test-Signature"), verdict)
    }

    @Test
    fun `a size-limit refusal is Unavailable, never Clean`() {
        val ready = CountDownLatch(1)
        val port = fakeClamd("INSTREAM size limit exceeded. ERROR", null, ready)
        ready.await(5, TimeUnit.SECONDS)

        val verdict = scanner(port).scan(ByteArray(8), "test")

        // The dangerous reading would be "not FOUND, therefore fine" — clamd declined to look at all.
        assertTrue(verdict is ScanVerdict.Unavailable, "got $verdict")
    }

    @Test
    fun `a dead clamd is Unavailable rather than an exception out of the endpoint`() {
        val free = ServerSocket(0).use { it.localPort } // closed → nothing listening

        val verdict = scanner(free).scan(ByteArray(8), "test")

        assertTrue(verdict is ScanVerdict.Unavailable, "got $verdict")
    }
}
