package com.qleex.common.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import tools.jackson.databind.ObjectMapper

private data class NamingProbe(
    val isActive: Boolean,
    val isCurrent: Boolean,
    val isoCode: String,
    val issued: Boolean,
    val name: String,
)

private data class DefaultsProbe(
    val displayName: String,
    val flag: Boolean = false,
    val count: Int = 7,
)

/**
 * The JSON contract our clients depend on. Two independent guarantees, both of which broke at some
 * point in this codebase:
 *  1. `isX` booleans stay published as `x` (qleex-web reads `active`, `current`, `featured`).
 *  2. Kotlin default parameter values ARE applied, so an omitted field does not 500.
 *
 * Runs against the REAL application ObjectMapper, not a hand-built one — that is the only mapper
 * whose behaviour the API actually has.
 */
@SpringBootTest(classes = [JacksonAutoConfiguration::class, JacksonConfig::class])
class JacksonNamingContractTest {

    @Autowired
    lateinit var mapper: ObjectMapper

    @Test
    fun `isX booleans keep their historical wire names`() {
        val json = mapper.writeValueAsString(NamingProbe(true, false, "RU", true, "x"))
        assertEquals(
            """{"active":true,"current":false,"isoCode":"RU","issued":true,"name":"x"}""",
            json,
        )
    }

    @Test
    fun `isX names round-trip on the way in as well`() {
        val probe = mapper.readValue(
            """{"active":true,"current":true,"isoCode":"RU","issued":false,"name":"n"}""",
            NamingProbe::class.java,
        )
        assertEquals(true, probe.isActive)
        assertEquals(true, probe.isCurrent)
        assertEquals("RU", probe.isoCode)
    }

    @Test
    fun `Kotlin default values are applied to omitted fields`() {
        val dto = mapper.readValue("""{"displayName":"n"}""", DefaultsProbe::class.java)
        assertEquals(false, dto.flag)
        assertEquals(7, dto.count) // the DECLARED default, not the JVM zero
    }
}
