package com.qleex.clientnotes.importing

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.servlet.autoconfigure.MultipartProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.util.unit.DataSize

/**
 * The client-import upload carries other people's personal data — names, phones, birthdays — and the
 * feature is documented, audited and legally justified (152-ФЗ поручение) on the promise that the file
 * lives only in memory: it is never written to disk or S3.
 *
 * Spring's default `file-size-threshold` is 0, which means EVERY multipart part is spooled to a temp
 * file. So the promise held by accident rather than by decision — in production `/tmp` is a tmpfs, so
 * the bytes stayed in RAM, but they still became a file, and outside production they became a file on
 * a real disk. This test pins the one setting that makes the spool path unreachable everywhere.
 */
@SpringBootTest(classes = [MultipartStaysInMemoryTest.Config::class])
class MultipartStaysInMemoryTest {

    @EnableConfigurationProperties(MultipartProperties::class)
    class Config

    @Autowired
    lateinit var multipart: MultipartProperties

    @Test
    fun `an upload never reaches the disk, whatever its size`() {
        val threshold = multipart.fileSizeThreshold
        val maxRequest = multipart.maxRequestSize ?: DataSize.ofBytes(Long.MAX_VALUE)

        // Strictly greater is what makes it unreachable: at equality a request of exactly the maximum
        // size still spools, and that is precisely the 10 000-client file we designed for.
        assertTrue(
            threshold.toBytes() >= maxRequest.toBytes(),
            "file-size-threshold (${threshold.toBytes()}B) must be at least max-request-size " +
                "(${maxRequest.toBytes()}B), otherwise a large import is written to a temp file on disk",
        )
    }
}
