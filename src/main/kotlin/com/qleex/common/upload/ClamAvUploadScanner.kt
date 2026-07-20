package com.qleex.common.upload

import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * clamd over TCP, INSTREAM. Written against the protocol directly rather than through a client
 * library: INSTREAM is a length-prefixed byte stream and a terminating zero-length chunk, and a
 * dependency for that would be more surface than code.
 *
 * Protocol: send `zINSTREAM\0`, then repeatedly a 4-byte big-endian length followed by that many
 * bytes, then a length of 0. clamd answers one line — `stream: OK` or `stream: <SIG> FOUND`, or
 * `INSTREAM size limit exceeded` if the upload is larger than clamd's own `StreamMaxLength`.
 */
class ClamAvUploadScanner(
    private val props: UploadScanProperties,
    private val meterRegistry: MeterRegistry,
) : UploadScanner {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun scan(bytes: ByteArray, context: String): ScanVerdict {
        val verdict = try {
            ask(bytes)
        } catch (e: Exception) {
            // Never let a scanner outage surface as a 500: the caller decides what an unanswered
            // scan means (see UploadScanProperties.failClosed).
            log.warn("clamd unavailable for {}: {}", context, e.toString())
            ScanVerdict.Unavailable(e.javaClass.simpleName)
        }
        count(verdict, context)
        return verdict
    }

    private fun ask(bytes: ByteArray): ScanVerdict {
        Socket().use { socket ->
            val timeoutMs = props.timeout.toMillis().toInt()
            socket.connect(InetSocketAddress(props.host, props.port), timeoutMs)
            socket.soTimeout = timeoutMs

            DataOutputStream(socket.getOutputStream().buffered()).let { out ->
                out.write("zINSTREAM\u0000".toByteArray(Charsets.US_ASCII))
                var offset = 0
                while (offset < bytes.size) {
                    val len = minOf(CHUNK, bytes.size - offset)
                    out.writeInt(len)
                    out.write(bytes, offset, len)
                    offset += len
                }
                out.writeInt(0) // end of stream
                out.flush()
            }

            return interpret(readReply(socket.getInputStream()))
        }
    }

    /**
     * The `z` command prefix asks clamd to NUL-terminate its answer, so the reply ends at `\0` — not
     * at a newline. Reading it as a line worked only by accident of the socket closing afterwards.
     */
    private fun readReply(input: java.io.InputStream): String {
        val buffer = StringBuilder()
        while (buffer.length < MAX_REPLY) {
            val b = input.read()
            if (b == -1 || b == 0) break
            buffer.append(b.toChar())
        }
        return buffer.toString().trim()
    }

    private fun interpret(reply: String): ScanVerdict = when {
        reply.isEmpty() -> ScanVerdict.Unavailable("empty reply")
        reply.endsWith("OK") -> ScanVerdict.Clean
        reply.endsWith("FOUND") ->
            // "stream: Eicar-Test-Signature FOUND" → the middle token is the signature name.
            ScanVerdict.Infected(reply.removePrefix("stream:").removeSuffix("FOUND").trim().ifEmpty { "unknown" })
        // Size limit and ERROR are the scanner declining to answer, not a clean bill of health.
        else -> ScanVerdict.Unavailable(reply.take(120))
    }

    private fun count(verdict: ScanVerdict, context: String) {
        val outcome = when (verdict) {
            is ScanVerdict.Clean -> "clean"
            is ScanVerdict.Infected -> "infected"
            is ScanVerdict.Skipped -> "skipped"
            is ScanVerdict.Unavailable -> "unavailable"
        }
        meterRegistry.counter("uploads.scan", "outcome", outcome, "context", context).increment()
    }

    private companion object {
        // clamd's own default read buffer; larger chunks buy nothing and risk its StreamMaxLength.
        const val CHUNK = 2048
        const val MAX_REPLY = 512
        // `z` prefix = NUL-terminated command AND NUL-terminated reply.
        val INSTREAM_COMMAND = "zINSTREAM\u0000".toByteArray(Charsets.US_ASCII)
    }
}
