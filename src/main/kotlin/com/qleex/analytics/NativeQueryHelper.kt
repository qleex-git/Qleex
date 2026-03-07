package com.qleex.analytics

import jakarta.persistence.EntityManager

/**
 * Type-safe wrappers for native SQL row-list queries, centralizing the unavoidable
 * JPA unchecked cast in one place instead of scattering @Suppress across business logic.
 *
 * Scope: ONLY for multi-column row result lists (resultList).
 * Scalar/singleResult queries (queryLong, queryDoubleOrNull) remain separate by design.
 */

@Suppress("UNCHECKED_CAST")
fun EntityManager.nativeQueryRows(sql: String, vararg params: Any): List<Array<Any>> {
    val q = createNativeQuery(sql)
    params.forEachIndexed { i, p -> q.setParameter(i + 1, p) }
    return q.resultList as List<Array<Any>>
}

@Suppress("UNCHECKED_CAST")
fun EntityManager.nativeQueryNullableRows(sql: String, vararg params: Any): List<Array<Any?>> {
    val q = createNativeQuery(sql)
    params.forEachIndexed { i, p -> q.setParameter(i + 1, p) }
    return q.resultList as List<Array<Any?>>
}

@Suppress("UNCHECKED_CAST")
fun EntityManager.nativeQueryRowsWithParams(sql: String, params: Map<Int, Any>): List<Array<Any>> {
    val q = createNativeQuery(sql)
    params.forEach { (i, p) -> q.setParameter(i, p) }
    return q.resultList as List<Array<Any>>
}
