package com.qleex.common.config

import io.swagger.v3.core.converter.ModelConverters
import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.media.ArraySchema
import io.swagger.v3.oas.models.media.BooleanSchema
import io.swagger.v3.oas.models.media.ObjectSchema
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.media.StringSchema
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private data class SchemaProbe(
    val isActive: Boolean,
    val isoCode: String,
    val issued: Boolean,
    val name: String,
)

/**
 * The published spec must describe the bytes we actually send. This is the seam where that broke:
 * springdoc builds schemas with its own Jackson-2 mapper and never sees [JacksonConfig]'s naming
 * strategy, so `isActive` was documented for a field the API publishes as `active` — and
 * `qleex-web` generates its client types FROM this spec.
 */
class OpenApiNamingCustomizerTest {

    private fun customize(openApi: OpenAPI): OpenAPI =
        openApi.also { OpenApiNamingCustomizer().legacyIsPrefixSchemaNaming().customise(it) }

    @Test
    fun `renames isX booleans in a schema swagger really produced`() {
        // Built by swagger-core itself, so the test fails if springdoc ever starts stripping the
        // prefix on its own and this customizer becomes a double-strip.
        val schemas = ModelConverters.getInstance().readAll(SchemaProbe::class.java)
        val openApi = OpenAPI().components(Components().apply { schemas.forEach { (n, s) -> addSchemas(n, s) } })

        val probe = customize(openApi).components.schemas["SchemaProbe"]!!
        val properties = probe.properties.keys

        assertTrue("active" in properties, "expected isActive to be published as `active`, got $properties")
        assertFalse("isActive" in properties)
        assertTrue("isoCode" in properties, "a String named isoCode is not an isX boolean")
        assertTrue("issued" in properties, "`issued` has no uppercase after `is` — not a prefix")
        assertTrue("name" in properties)
    }

    @Test
    fun `renames the property inside the required list too`() {
        val schema: Schema<*> = ObjectSchema()
            .addProperty("isActive", BooleanSchema())
            .addProperty("name", StringSchema())
        schema.required = mutableListOf("isActive", "name")

        val out = customize(OpenAPI().components(Components().addSchemas("S", schema)))
            .components.schemas["S"]!!

        // A stale `required: [isActive]` makes every generated client reject a valid response.
        assertEquals(listOf("active", "name"), out.required)
    }

    @Test
    fun `descends into array items and nested objects`() {
        val nested = ObjectSchema().addProperty("isPrimary", BooleanSchema())
        val root: Schema<*> = ObjectSchema()
            .addProperty("items", ArraySchema().items(nested))
            .addProperty("child", ObjectSchema().addProperty("isDefault", BooleanSchema()))

        val out = customize(OpenAPI().components(Components().addSchemas("S", root)))
            .components.schemas["S"]!!

        assertTrue("primary" in (out.properties["items"]!!.items.properties.keys))
        assertTrue("default" in (out.properties["child"]!!.properties.keys))
    }

    @Test
    fun `leaves a non-boolean isX property alone`() {
        // `isSomething: string` is not something the serialiser renames, so neither do we.
        val schema: Schema<*> = ObjectSchema().addProperty("isState", StringSchema())

        val out = customize(OpenAPI().components(Components().addSchemas("S", schema)))
            .components.schemas["S"]!!

        assertTrue("isState" in out.properties.keys)
    }

    @Test
    fun `keeps both properties when the stripped name is already taken`() {
        // Renaming would silently drop one of the two; the serialiser would have the same collision,
        // and dropping a documented field is worse than documenting an odd one.
        val schema: Schema<*> = ObjectSchema()
            .addProperty("isActive", BooleanSchema())
            .addProperty("active", BooleanSchema())

        val out = customize(OpenAPI().components(Components().addSchemas("S", schema)))
            .components.schemas["S"]!!

        assertEquals(setOf("isActive", "active"), out.properties.keys)
    }

    @Test
    fun `tolerates a document with no components at all`() {
        customize(OpenAPI()) // an empty spec must not blow up the /v3/api-docs endpoint
    }
}
