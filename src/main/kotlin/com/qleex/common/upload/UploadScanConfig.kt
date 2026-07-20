package com.qleex.common.upload

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@ConfigurationProperties(prefix = "app.uploads.scan")
data class UploadScanProperties(
    /** OFF by default. Turning it on without a reachable clamd fails uploads — see [failClosed]. */
    val enabled: Boolean = false,
    val host: String = "clamav",
    val port: Int = 3310,
    val timeout: Duration = Duration.ofSeconds(10),
    /**
     * What to do when the scanner is configured but silent. `true` (default) rejects the upload:
     * once we have promised a master that files are checked, quietly not checking one is the worse
     * failure. Flip it only to ride out a clamd outage, and put it back.
     */
    val failClosed: Boolean = true,
)

@Configuration
@EnableConfigurationProperties(UploadScanProperties::class)
class UploadScanConfig {

    @Bean
    @ConditionalOnProperty(prefix = "app.uploads.scan", name = ["enabled"], havingValue = "true")
    fun clamAvUploadScanner(props: UploadScanProperties, meterRegistry: MeterRegistry): UploadScanner =
        ClamAvUploadScanner(props, meterRegistry)

    /**
     * The default. Declared as a fallback rather than as the enabled-false branch so that any future
     * scanner bean simply wins, and so a misconfiguration can never leave the context without one.
     */
    @Bean
    @ConditionalOnMissingBean(UploadScanner::class)
    fun noopUploadScanner(): UploadScanner = NoopUploadScanner
}

object NoopUploadScanner : UploadScanner {
    override fun scan(bytes: ByteArray, context: String): ScanVerdict = ScanVerdict.Skipped
}
