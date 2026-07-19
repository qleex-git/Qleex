package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportOptions
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import tools.jackson.databind.ObjectMapper

/**
 * A partial options payload must behave exactly like the conservative default. This runs against the
 * application's real mapper, so it also guards the Kotlin-defaults wiring in JacksonConfig.
 */
@SpringBootTest(classes = [JacksonAutoConfiguration::class, com.qleex.common.config.JacksonConfig::class])
class ImportOptionsWireTest {
    @Autowired lateinit var mapper: ObjectMapper

    @Test
    fun `a partial options payload keeps the conservative defaults`() {
        val o = mapper.readValue("""{"createTags":true}""", ImportOptions::class.java)
        assertTrue(o.createTags)
        assertTrue(o.updateExisting) // default ON
        assertFalse(o.overwriteExisting) // default OFF
    }

    @Test
    fun `an empty payload equals the documented default`() {
        val o = mapper.readValue("{}", ImportOptions::class.java)
        assertFalse(o.createTags)
        assertTrue(o.updateExisting)
        assertFalse(o.overwriteExisting)
    }

    @Test
    fun `explicit false is honoured, not treated as absent`() {
        val o = mapper.readValue("""{"updateExisting":false}""", ImportOptions::class.java)
        assertFalse(o.updateExisting)
    }
}
