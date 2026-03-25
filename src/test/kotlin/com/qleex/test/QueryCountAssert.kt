package com.qleex.test

import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import org.hibernate.SessionFactory
import org.junit.jupiter.api.Assertions.assertTrue

class QueryCountAssert(
    private val emf: EntityManagerFactory,
    private val em: EntityManager,
) {
    fun <T> assertQueryBudget(description: String, maxStatements: Int, block: () -> T): T {
        try { em.flush() } catch (_: Exception) { /* no active transaction */ }
        em.clear()

        val stats = emf.unwrap(SessionFactory::class.java).statistics
        stats.clear()

        val result = block()

        val count = stats.prepareStatementCount
        assertTrue(
            count <= maxStatements,
            "$description: expected <=$maxStatements statements, actual=$count" +
                " (entityLoads=${stats.entityLoadCount}, collectionFetches=${stats.collectionFetchCount})",
        )
        return result
    }
}
