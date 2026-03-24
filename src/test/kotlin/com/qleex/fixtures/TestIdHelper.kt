package com.qleex.fixtures

import java.util.UUID

object TestIdHelper {
    fun setId(entity: Any, id: UUID) {
        var clazz: Class<*>? = entity.javaClass
        while (clazz != null) {
            try {
                val field = clazz.getDeclaredField("id")
                field.isAccessible = true
                field.set(entity, id)
                return
            } catch (_: NoSuchFieldException) {
                clazz = clazz.superclass
            }
        }
        throw IllegalArgumentException("No 'id' field found on ${entity.javaClass.simpleName} or its superclasses")
    }
}
