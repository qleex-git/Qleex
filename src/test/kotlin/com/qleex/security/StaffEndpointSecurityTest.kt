package com.qleex.security

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.*
import java.lang.reflect.Method

/**
 * Reflection-based deny-by-default test.
 * Every handler method in staff controllers MUST have @PreAuthorize.
 */
class StaffEndpointSecurityTest {

    private val staffControllerPackages = listOf(
        "com.qleex.admin",
        "com.qleex.payments.admin",
        "com.qleex.payments.payout",
        "com.qleex.analytics",
        "com.qleex.support",
        // PR-23 review-fix MED-4: notifications.admin houses
        // EmailSuppressionAdminController + PostboxSimulateController.
        // Closing the coverage gap that previously bypassed
        // @PreAuthorize + DANGEROUS_PERMISSIONS reason-field checks.
        "com.qleex.notifications.admin",
    )

    private val mappingAnnotations = setOf(
        GetMapping::class.java,
        PostMapping::class.java,
        PutMapping::class.java,
        PatchMapping::class.java,
        DeleteMapping::class.java,
        RequestMapping::class.java,
    )

    private val staffPrefixes = setOf("/api/v1/admin", "/api/v1/support")

    private fun isStaffController(clazz: Class<*>): Boolean {
        if (!clazz.isAnnotationPresent(RestController::class.java)) return false
        val mapping = clazz.getAnnotation(RequestMapping::class.java) ?: return false
        val paths = mapping.value.toList() + mapping.path.toList()
        return paths.any { path -> staffPrefixes.any { path.startsWith(it) } }
    }

    private fun isHandlerMethod(method: Method): Boolean =
        mappingAnnotations.any { method.isAnnotationPresent(it) }

    private fun hasPreAuthorize(method: Method): Boolean =
        // PR-23 review-fix: also accept class-level @PreAuthorize as
        // valid coverage for the method. EmailSuppressionAdminController
        // and PostboxSimulateController both gate the entire class with
        // a single class-level annotation — a Spring-supported pattern
        // that the previous method-only check missed (the controllers
        // were excluded from the scan before, so the gap was hidden).
        method.isAnnotationPresent(PreAuthorize::class.java) ||
            method.declaringClass.isAnnotationPresent(PreAuthorize::class.java)

    private fun findStaffControllers(): List<Class<*>> {
        val classLoader = Thread.currentThread().contextClassLoader
        return staffControllerPackages.flatMap { pkg ->
            val path = pkg.replace('.', '/')
            val resources = classLoader.getResources(path)
            resources.toList().flatMap { url ->
                val dir = java.io.File(url.toURI())
                if (!dir.isDirectory) return@flatMap emptyList()
                dir.listFiles()?.filter { it.name.endsWith(".class") && !it.name.contains('$') }
                    ?.mapNotNull { file ->
                        val className = "$pkg.${file.nameWithoutExtension}"
                        runCatching { Class.forName(className) }.getOrNull()
                    }?.filter { isStaffController(it) }
                    ?: emptyList()
            }
        }
    }

    @Test
    fun `all staff controller handler methods have PreAuthorize`() {
        val controllers = findStaffControllers()
        assertTrue(controllers.isNotEmpty(), "No staff controllers found — test setup problem")

        val violations = mutableListOf<String>()
        for (clazz in controllers) {
            for (method in clazz.declaredMethods) {
                if (!isHandlerMethod(method)) continue
                if (!hasPreAuthorize(method)) {
                    violations.add("${clazz.simpleName}.${method.name}() is missing @PreAuthorize")
                }
            }
        }

        assertTrue(violations.isEmpty()) {
            "Staff endpoints without @PreAuthorize:\n${violations.joinToString("\n  - ", prefix = "  - ")}"
        }
    }

    @Test
    fun `dangerous write endpoints accept DTO with reason field`() {
        val controllers = findStaffControllers()
        val mutatingAnnotations = setOf(
            PostMapping::class.java, PutMapping::class.java,
            PatchMapping::class.java, DeleteMapping::class.java,
        )

        val violations = mutableListOf<String>()
        for (clazz in controllers) {
            for (method in clazz.declaredMethods) {
                if (!isHandlerMethod(method)) continue
                val isMutating = mutatingAnnotations.any { method.isAnnotationPresent(it) }
                if (!isMutating) continue

                val preAuth = method.getAnnotation(PreAuthorize::class.java) ?: continue
                val permName = Regex("PERM_(\\w+)").find(preAuth.value)?.groupValues?.get(1) ?: continue
                val perm = runCatching { Permission.valueOf(permName) }.getOrNull() ?: continue

                if (!perm.isDangerousWrite) continue

                // Dangerous write — must have a parameter with a 'reason' field
                val hasReasonParam = method.parameters.any { param ->
                    param.type.declaredFields.any { it.name == "reason" }
                }

                if (!hasReasonParam) {
                    violations.add("${clazz.simpleName}.${method.name}() is a dangerous write but does not accept a DTO with 'reason' field")
                }
            }
        }

        assertTrue(violations.isEmpty()) {
            "Dangerous write endpoints without 'reason' DTO:\n${violations.joinToString("\n  - ", prefix = "  - ")}"
        }
    }
}
