package com.qleex.security

import org.springframework.context.annotation.Configuration
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * Registers the [MustChangePasswordInterceptor] over the privileged staff surfaces. Scoped to
 * admin/support (not /auth — change-password must stay reachable; not /app — generic surface).
 */
@Configuration
class WebMvcConfig(
    private val mustChangePasswordInterceptor: MustChangePasswordInterceptor,
) : WebMvcConfigurer {

    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(mustChangePasswordInterceptor)
            .addPathPatterns("/api/v1/admin/**", "/api/v1/support/**")
    }
}
