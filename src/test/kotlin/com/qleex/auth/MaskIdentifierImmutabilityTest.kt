package com.qleex.auth

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Method
import sun.misc.Unsafe

/**
 * F18 — locks down `AuthService.maskIdentifier` output for known inputs.
 *
 * The masker's output flows into `audit_events.metadata`; that text is
 * canonicalised and hashed by the V25 trigger. Changing the masking format
 * silently breaks any future re-serialisation of historical metadata. This
 * test fails the build if the format changes — the failure is the
 * deliberate signal to either (a) revert the format change, or (b) accept
 * that no production code may ever re-serialise an audit row's metadata
 * through the new masker.
 */
class MaskIdentifierImmutabilityTest {

    private val method: Method = AuthService::class.java
        .getDeclaredMethod("maskIdentifier", String::class.java)
        .apply { isAccessible = true }

    /**
     * `maskIdentifier` is a private member function but logically pure (no
     * `this` access). To test without constructing AuthService — which has
     * a long constructor chain — allocate an uninitialized instance via
     * Unsafe and invoke through reflection.
     */
    private val instance: AuthService = run {
        val unsafeField = Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as Unsafe
        unsafe.allocateInstance(AuthService::class.java) as AuthService
    }

    private fun mask(input: String): String = method.invoke(instance, input) as String

    @Test
    fun `RU phone preserves first two characters`() {
        assertEquals("+7***", mask("+79991234567"))
    }

    @Test
    fun `non-russia E164 phone preserves first two`() {
        assertEquals("+4***", mask("+447700900000"))
    }

    @Test
    fun `email with long domain preserves two-char domain prefix`() {
        assertEquals("us***@ex***", mask("user@example.com"))
    }

    @Test
    fun `email with short domain replaces full domain with stars`() {
        assertEquals("us***@***", mask("user@a.io"))
    }

    @Test
    fun `unknown shape returns triple-star sentinel`() {
        assertEquals("***", mask("opaque-handle"))
    }
}
