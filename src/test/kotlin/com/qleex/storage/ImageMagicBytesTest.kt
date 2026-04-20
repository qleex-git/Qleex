package com.qleex.storage

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImageMagicBytesTest {

    @Test
    fun `valid JPEG magic bytes`() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
        assertTrue(ImageMagicBytes.isValidImage(bytes))
    }

    @Test
    fun `valid PNG magic bytes`() {
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00)
        assertTrue(ImageMagicBytes.isValidImage(bytes))
    }

    @Test
    fun `GIF87a rejected (not in allowed image types)`() {
        val bytes = "GIF87a".toByteArray(Charsets.US_ASCII) + ByteArray(10)
        assertFalse(ImageMagicBytes.isValidImage(bytes))
    }

    @Test
    fun `GIF89a rejected (not in allowed image types)`() {
        val bytes = "GIF89a".toByteArray(Charsets.US_ASCII) + ByteArray(10)
        assertFalse(ImageMagicBytes.isValidImage(bytes))
    }

    @Test
    fun `valid WebP magic bytes`() {
        val bytes = ByteArray(12)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(bytes, 0)
        "WEBP".toByteArray(Charsets.US_ASCII).copyInto(bytes, 8)
        assertTrue(ImageMagicBytes.isValidImage(bytes))
    }

    @Test
    fun `random bytes rejected`() {
        val bytes = byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x0B)
        assertFalse(ImageMagicBytes.isValidImage(bytes))
    }

    @Test
    fun `empty array rejected`() {
        assertFalse(ImageMagicBytes.isValidImage(ByteArray(0)))
    }

    @Test
    fun `too-small array rejected`() {
        val bytes = byteArrayOf(0x01, 0x02, 0x03)
        assertFalse(ImageMagicBytes.isValidImage(bytes))
    }

    @Test
    fun `RIFF header but too short for WebP`() {
        val bytes = "RIFF1234".toByteArray(Charsets.US_ASCII) // 8 bytes, no WEBP marker
        assertFalse(ImageMagicBytes.isValidImage(bytes))
    }
}
