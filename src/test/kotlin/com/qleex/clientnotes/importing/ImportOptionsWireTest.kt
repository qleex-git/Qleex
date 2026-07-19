package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportOptions
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper

/**
 * Jackson 3 without the Kotlin module does NOT apply Kotlin default values: a field the client omits
 * arrives as null. These accessors must therefore carry the defaults themselves — a partial options
 * payload has to behave exactly like the conservative default, not blow up.
 */
class ImportOptionsWireTest {
    private val mapper = ObjectMapper()

    @Test
    fun `a partial options payload keeps the conservative defaults`() {
        val o = mapper.readValue("""{"createTags":true}""", ImportOptions::class.java)
        assertTrue(o.createTagsEnabled)
        assertTrue(o.updateExistingEnabled) // default ON
        assertFalse(o.overwriteExistingEnabled) // default OFF
    }

    @Test
    fun `an empty payload equals the documented default`() {
        val o = mapper.readValue("{}", ImportOptions::class.java)
        assertFalse(o.createTagsEnabled)
        assertTrue(o.updateExistingEnabled)
        assertFalse(o.overwriteExistingEnabled)
    }

    @Test
    fun `explicit false is honoured, not treated as absent`() {
        val o = mapper.readValue("""{"updateExisting":false}""", ImportOptions::class.java)
        assertFalse(o.updateExistingEnabled)
    }
}
