package com.qleex.common.config

import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.media.Schema
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Makes the published OpenAPI schema agree with what the API actually sends.
 *
 * The runtime mapper strips the `is` prefix from Kotlin `Boolean` properties (see
 * [LegacyIsPrefixNaming]) so `isActive` goes on the wire as `active`. springdoc cannot see that:
 * its whole schema pipeline runs on a SEPARATE Jackson-2 mapper (`ObjectMapperProvider extends
 * ObjectMapperFactory`), while our customizer applies to the Jackson-3 mapper Boot 4 serialises
 * with. The result was a spec that documented `isActive` for a field the server publishes as
 * `active` — and `qleex-web/src/types/api-generated.ts` is generated FROM that spec, so the
 * generated client was wrong for every `isX` boolean in the API.
 *
 * Fixing it at the mapper level would mean fighting springdoc's internals; the honest place is the
 * artefact that is wrong. This walks the finished document and applies the same rule the serialiser
 * does — including the `required` list, which references property names too.
 */
@Configuration
class OpenApiNamingCustomizer {

    @Bean
    fun legacyIsPrefixSchemaNaming(): OpenApiCustomizer = OpenApiCustomizer { openApi ->
        openApi.components?.schemas?.values?.forEach { renameBooleanProperties(it) }
    }

    companion object {
        /**
         * Renames `isX` → `x` for BOOLEAN properties of [schema] (and of any nested inline schema),
         * mirroring [LegacyIsPrefixNaming]. Type-guarded exactly the same way, so a `String` named
         * `isoCode` is untouched.
         */
        fun renameBooleanProperties(schema: Schema<*>?) {
            if (schema == null) return

            val properties = schema.properties
            if (properties != null) {
                // Collect first: renaming while iterating the same map would be a concurrent
                // modification, and a rename can also collide with an existing key.
                val renames = properties.entries
                    .filter { (name, prop) -> isBooleanSchema(prop) && isPrefixed(name) }
                    .map { it.key to stripIsPrefix(it.key) }
                    .filter { (_, renamed) -> !properties.containsKey(renamed) }

                for ((old, renamed) in renames) {
                    properties.remove(old)?.let { properties[renamed] = it }
                    schema.required?.let { required ->
                        val idx = required.indexOf(old)
                        if (idx >= 0) required[idx] = renamed
                    }
                }
                properties.values.forEach { renameBooleanProperties(it) }
            }

            // Arrays and maps carry the real shape one level down.
            renameBooleanProperties(schema.items)
            (schema.additionalProperties as? Schema<*>)?.let { renameBooleanProperties(it) }
        }

        private fun isBooleanSchema(schema: Schema<*>?): Boolean =
            schema?.type == "boolean" || schema?.types?.contains("boolean") == true

        private fun isPrefixed(name: String): Boolean =
            name.length >= 3 && name.startsWith("is") && name[2].isUpperCase()

        private fun stripIsPrefix(name: String): String = name[2].lowercaseChar() + name.substring(3)
    }
}
