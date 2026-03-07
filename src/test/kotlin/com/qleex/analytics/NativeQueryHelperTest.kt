package com.qleex.analytics

import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*

class NativeQueryHelperTest {

    private val em: EntityManager = mock()

    @Test
    fun `nativeQueryRows passes parameters correctly`() {
        val mockQuery = mock<Query> {
            on { setParameter(any<Int>(), anyOrNull()) } doReturn it
            on { resultList } doReturn listOf(arrayOf<Any>("a", 1L))
        }
        whenever(em.createNativeQuery(any<String>())).thenReturn(mockQuery)

        val result = em.nativeQueryRows("SELECT x, y FROM t WHERE a = ?1 AND b = ?2", "val1", "val2")

        assertEquals(1, result.size)
        assertEquals("a", result[0][0])
        val inOrder = inOrder(mockQuery)
        inOrder.verify(mockQuery).setParameter(1, "val1")
        inOrder.verify(mockQuery).setParameter(2, "val2")
    }

    @Test
    fun `nativeQueryRowsWithParams passes map parameters`() {
        val mockQuery = mock<Query> {
            on { setParameter(any<Int>(), anyOrNull()) } doReturn it
            on { resultList } doReturn listOf(arrayOf<Any>("ev", 5L))
        }
        whenever(em.createNativeQuery(any<String>())).thenReturn(mockQuery)

        val params = mapOf(1 to listOf("a", "b"), 2 to "from", 3 to "to")
        val result = em.nativeQueryRowsWithParams("SELECT e, c FROM t WHERE e IN (?1) AND d >= ?2 AND d < ?3", params)

        assertEquals(1, result.size)
        verify(mockQuery).setParameter(1, listOf("a", "b"))
        verify(mockQuery).setParameter(2, "from")
        verify(mockQuery).setParameter(3, "to")
    }
}
