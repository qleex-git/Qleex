package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportMapping
import com.qleex.clientnotes.importing.enums.ImportColumn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper

/**
 * The mapping crosses the wire as JSON, where object keys are ALWAYS strings — but the Kotlin type is
 * `Map<Int, ImportColumn>`. If that coercion ever stopped working the mapping would deserialize into
 * an empty/odd map and the import would silently fall back to the automatic guess, importing a
 * DIFFERENT reading of the file than the master approved. Pin it.
 */
class ImportMappingWireTest {

    // Plain mapper, as other unit tests in this repo construct it.
    private val mapper = ObjectMapper()

    @Test
    fun `string JSON keys deserialize into Int column indices`() {
        val json = """{"sheetIndex":1,"headerRow":2,"columns":{"0":"NAME","3":"PHONE"}}"""
        val mapping = mapper.readValue(json, ImportMapping::class.java)

        assertEquals(1, mapping.sheetIndex)
        assertEquals(2, mapping.headerRow)
        assertEquals(mapOf(0 to ImportColumn.NAME, 3 to ImportColumn.PHONE), mapping.columns)
    }

    @Test
    fun `an omitted mapping field stays null so the parser keeps guessing that part`() {
        val mapping = mapper.readValue("""{"columns":{"0":"NAME"}}""", ImportMapping::class.java)
        assertEquals(null, mapping.sheetIndex)
        assertEquals(null, mapping.headerRow)
    }
}
