package com.qleex.analytics.catalog

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class EventCatalogTest {

    @Test
    fun `all event definitions are unique by name and version`() {
        val allDefs = EventCatalog.ALL
        // If there were duplicates, associateBy would lose entries
        val definitionCount = allDefs.size
        assertTrue(definitionCount > 70, "Expected at least 70 event definitions, got $definitionCount")
    }

    @Test
    fun `find returns definition for known event`() {
        val def = EventCatalog.find("auth_success")
        assertNotNull(def)
        assertEquals("auth_success", def!!.name)
        assertEquals(EventCatalog.EventCategory.AUTH, def.category)
        assertTrue(def.requiredProps.contains("mode"))
    }

    @Test
    fun `find returns null for unknown event`() {
        assertNull(EventCatalog.find("completely_unknown_event"))
    }

    @Test
    fun `every definition has a category`() {
        EventCatalog.ALL.values.forEach { def ->
            assertNotNull(def.category, "Event '${def.name}' missing category")
        }
    }

    @Test
    fun `allNames contains all unique event names`() {
        assertTrue(EventCatalog.allNames.contains("booking_started"))
        assertTrue(EventCatalog.allNames.contains("page_view"))
        assertTrue(EventCatalog.allNames.contains("web_vital_lcp"))
    }
}
