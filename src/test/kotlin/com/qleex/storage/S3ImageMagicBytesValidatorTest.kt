package com.qleex.storage

import com.qleex.common.exception.BusinessRuleException
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class S3ImageMagicBytesValidatorTest {

    @Mock lateinit var storageService: StorageService

    private val meterRegistry = SimpleMeterRegistry()
    private lateinit var validator: S3ImageMagicBytesValidator

    private val key = "portfolio/original/u1/photo.jpg"
    private val etag = "abc-etag-123"

    // JPEG SOI marker (FF D8 FF E0) + 8 trailing bytes for padding.
    private val validJpegHead = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
    )
    // SVG opens with `<svg` — clearly NOT a JPEG/PNG/WebP signature.
    private val maliciousSvgHead = "<svg xmlns".toByteArray()

    @BeforeEach
    fun setUp() {
        validator = S3ImageMagicBytesValidator(storageService, meterRegistry)
    }

    @Test
    fun `accepts a valid JPEG and ticks the validated counter`() {
        whenever(storageService.getObjectEtag(eq(key))).thenReturn(etag)
        whenever(storageService.downloadObjectRange(eq(key), eq(0L), eq(11L))).thenReturn(validJpegHead)

        validator.validate(key)

        assertEquals(1.0, meterRegistry.counter("storage.magic_bytes.validated").count())
        assertEquals(0.0, meterRegistry.counter("storage.magic_bytes.rejected").count())
    }

    @Test
    fun `rejects an SVG masquerading as JPEG via Content-Type`() {
        // The presigned-PUT path checks Content-Type == image/jpeg, which
        // S3 doesn't validate against the actual bytes. This validator is
        // the layer that catches the polyglot.
        whenever(storageService.getObjectEtag(eq(key))).thenReturn(etag)
        whenever(storageService.downloadObjectRange(eq(key), eq(0L), eq(11L))).thenReturn(maliciousSvgHead)

        val ex = assertThrows(BusinessRuleException::class.java) { validator.validate(key) }
        assertEquals("Файл не является изображением допустимого формата (JPEG, PNG или WebP)", ex.message)
        assertEquals(1.0, meterRegistry.counter("storage.magic_bytes.rejected").count())
        assertEquals(0.0, meterRegistry.counter("storage.magic_bytes.validated").count())
    }

    @Test
    fun `re-validates after etag change to defeat stale-cache replacement attack`() {
        // First call → validates + caches under etag #1.
        whenever(storageService.getObjectEtag(eq(key))).thenReturn("etag-1")
        whenever(storageService.downloadObjectRange(eq(key), eq(0L), eq(11L))).thenReturn(validJpegHead)
        validator.validate(key)

        // Attacker overwrites the same key with malicious bytes; S3
        // returns a new etag, the cache key changes, and the validator
        // re-reads + rejects.
        whenever(storageService.getObjectEtag(eq(key))).thenReturn("etag-2")
        whenever(storageService.downloadObjectRange(eq(key), eq(0L), eq(11L))).thenReturn(maliciousSvgHead)
        assertThrows(BusinessRuleException::class.java) { validator.validate(key) }
    }

    @Test
    fun `cache-hit skips the Range read on second invocation`() {
        whenever(storageService.getObjectEtag(eq(key))).thenReturn(etag)
        whenever(storageService.downloadObjectRange(eq(key), eq(0L), eq(11L))).thenReturn(validJpegHead)

        validator.validate(key)
        validator.validate(key)

        // First call: 1× downloadObjectRange + 0× cache_hit.
        // Second call: same etag, lookup hits → 0 additional Range reads.
        verify(storageService, times(1)).downloadObjectRange(any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("storage.magic_bytes.cache_hit").count())
    }

    @Test
    fun `HEAD failure falls through to async pipeline without throwing`() {
        // S3 blip on HEAD shouldn't block legitimate uploads — the
        // async ImageProcessingHandler will catch any polyglot on its
        // full-download pass. Counter ticks so we see the degradation.
        whenever(storageService.getObjectEtag(eq(key))).thenThrow(RuntimeException("S3 5xx"))

        validator.validate(key) // no throw

        verify(storageService, never()).downloadObjectRange(any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("storage.magic_bytes.s3_read_failure", "phase", "head", "reason", "RuntimeException").count())
    }

    @Test
    fun `Range read failure falls through to async pipeline`() {
        whenever(storageService.getObjectEtag(eq(key))).thenReturn(etag)
        whenever(storageService.downloadObjectRange(eq(key), eq(0L), eq(11L)))
            .thenThrow(RuntimeException("S3 timeout"))

        validator.validate(key) // no throw

        assertEquals(1.0, meterRegistry.counter("storage.magic_bytes.s3_read_failure", "phase", "range", "reason", "RuntimeException").count())
    }

    @Test
    fun `missing etag short-circuits without read`() {
        whenever(storageService.getObjectEtag(eq(key))).thenReturn(null)

        validator.validate(key)

        verify(storageService, never()).downloadObjectRange(any(), any(), any())
    }
}
