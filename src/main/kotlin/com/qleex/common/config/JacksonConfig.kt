package com.qleex.common.config

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
import org.springframework.context.annotation.Bean
import tools.jackson.databind.PropertyNamingStrategy
import tools.jackson.databind.cfg.MapperConfig
import tools.jackson.databind.introspect.AnnotatedField
import tools.jackson.databind.introspect.AnnotatedMethod
import tools.jackson.databind.introspect.AnnotatedParameter
import tools.jackson.databind.json.JsonMapper

/**
 * Keeps the JSON wire format stable now that the Jackson-3 Kotlin module is on the classpath.
 *
 * Why the module is needed: Spring Boot 4 serialises with Jackson 3 (`tools.jackson`). Without ITS
 * Kotlin module, Kotlin default parameter values are not applied during deserialization — a field
 * the client omits arrives as `null`, which for a non-null primitive is an immediate 500
 * ("Cannot map `null` into type `boolean`"). That was a live defect on `POST /app/masters/me`.
 *
 * Why this config exists: the module also changes how Kotlin `val isActive: Boolean` is NAMED. Plain
 * Jackson derives the name from the `isActive()` getter and publishes `active`; the Kotlin module
 * publishes the property name `isActive`. Our clients (qleex-web and the mobile apps) read `active`,
 * `current`, `featured` — renaming ~54 fields across the API would break them all.
 *
 * [LegacyIsPrefixNaming] restores the getter-derived spelling in ONE place, for every existing and
 * future field, instead of scattering `@JsonProperty` over every boolean. It is deliberately typed:
 * only `Boolean`-typed members are touched, so a `String` called `isoCode` is left alone.
 *
 * Registered as an AUTO-configuration rather than a plain `@Configuration` so it also applies inside
 * `@WebMvcTest` slices, which do not component-scan user configuration. Without that, 53 controller
 * slices would serialise differently from production — and the tests would be asserting a contract
 * the running application does not have.
 */
@AutoConfiguration(after = [JacksonAutoConfiguration::class])
class JacksonConfig {

    @Bean
    fun legacyBooleanNamingCustomizer(): JsonMapperBuilderCustomizer =
        JsonMapperBuilderCustomizer { builder: JsonMapper.Builder ->
            builder.propertyNamingStrategy(LegacyIsPrefixNaming)
        }
}

/**
 * `isActive` → `active`, but only for booleans — matching what Jackson produced from the getter
 * before the Kotlin module was added. Applied to fields, getters, setters and constructor
 * parameters so serialization and deserialization stay symmetric.
 */
object LegacyIsPrefixNaming : PropertyNamingStrategy() {

    override fun nameForField(config: MapperConfig<*>, field: AnnotatedField, defaultName: String): String =
        strip(defaultName, field.rawType)

    override fun nameForGetterMethod(config: MapperConfig<*>, method: AnnotatedMethod, defaultName: String): String =
        strip(defaultName, method.rawReturnType)

    override fun nameForSetterMethod(config: MapperConfig<*>, method: AnnotatedMethod, defaultName: String): String =
        strip(defaultName, if (method.parameterCount > 0) method.getRawParameterType(0) else null)

    override fun nameForConstructorParameter(
        config: MapperConfig<*>,
        param: AnnotatedParameter,
        defaultName: String,
    ): String = strip(defaultName, param.rawType)

    private fun strip(name: String, type: Class<*>?): String {
        if (type != java.lang.Boolean.TYPE && type != java.lang.Boolean::class.java) return name
        // Only `is` + an uppercase letter — `issued` / `isoCode` must stay untouched.
        if (name.length < 3 || !name.startsWith(IS_PREFIX) || !name[2].isUpperCase()) return name
        return name[2].lowercaseChar() + name.substring(3)
    }

    private const val IS_PREFIX = "is"
    private fun readResolve(): Any = LegacyIsPrefixNaming
}
