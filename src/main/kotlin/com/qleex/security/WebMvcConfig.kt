package com.qleex.security

import com.qleex.masters.web.ServiceCategoryConverter
import org.springframework.context.annotation.Configuration
import org.springframework.format.FormatterRegistry
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * Registers the [MustChangePasswordInterceptor] over the privileged staff surfaces. Scoped to
 * admin/support (not /auth — change-password must stay reachable; not /app — generic surface).
 */
@Configuration
class WebMvcConfig(
    private val mustChangePasswordInterceptor: MustChangePasswordInterceptor,
    private val mustEnrollMfaInterceptor: MustEnrollMfaInterceptor,
) : WebMvcConfigurer {

    override fun addFormatters(registry: FormatterRegistry) {
        // Map retired taxonomy-v1 ?category= values to v2 so stale deep-links
        // don't 400 (mirrors the frontend LEGACY_CATEGORY_ALIASES).
        registry.addConverter(ServiceCategoryConverter())
    }

    override fun addInterceptors(registry: InterceptorRegistry) {
        // Order matters: change-password first, then enroll-MFA. Both scoped to admin/support
        // (not /auth, not /app — change-password + /app/me/mfa enrollment must stay reachable).
        registry.addInterceptor(mustChangePasswordInterceptor)
            .addPathPatterns("/api/v1/admin/**", "/api/v1/support/**")
        registry.addInterceptor(mustEnrollMfaInterceptor)
            .addPathPatterns("/api/v1/admin/**", "/api/v1/support/**")
    }
}
