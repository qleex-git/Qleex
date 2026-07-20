package com.qleex.security

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles
import org.springframework.http.MediaType
import org.springframework.security.authorization.AuthorizationDecision
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource
import java.net.InetAddress

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
class SecurityConfig(
    private val jwtAuthFilter: JwtAuthFilter,
    private val rateLimitFilter: RateLimitFilter,
    private val correlationIdFilter: CorrelationIdFilter,
    private val staffIpAllowlistFilter: StaffIpAllowlistFilter,
    private val corsProperties: CorsProperties,
    private val environment: Environment,
    private val clientIpResolver: ClientIpResolver,
) {
    private fun isPrivateOrLoopback(ip: String?): Boolean {
        if (ip.isNullOrBlank()) return false
        val addr = runCatching { InetAddress.getByName(ip) }.getOrNull() ?: return false
        return addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress
    }

    @Bean
    fun corsConfigurationSource(): CorsConfigurationSource {
        val config = CorsConfiguration().apply {
            allowedOrigins = corsProperties.allowedOrigins
            allowedMethods = listOf("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH")
            allowedHeaders = listOf("Authorization", "Content-Type", "X-Request-Id", "X-Turnstile-Token", "X-Registration-Context", "X-Device-Id")
            exposedHeaders = listOf("X-Request-Id")
            allowCredentials = true
            maxAge = 86400L
        }
        return UrlBasedCorsConfigurationSource().apply {
            registerCorsConfiguration("/**", config)
        }
    }

    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
        val isE2e = environment.acceptsProfiles(Profiles.of("e2e"))
        val isStaging = environment.acceptsProfiles(Profiles.of("staging"))
        val testEnabled = environment.getProperty("app.test.enabled", Boolean::class.java, false)

        return http
            .cors { it.configurationSource(corsConfigurationSource()) }
            .csrf { it.disable() }
            .headers { headers ->
                headers.frameOptions { it.deny() }
                headers.contentTypeOptions { }
                headers.httpStrictTransportSecurity { hsts ->
                    hsts.includeSubDomains(true)
                    hsts.maxAgeInSeconds(31536000)
                    hsts.preload(true)
                }
                // CSP: defense-in-depth for accidental browser rendering of API responses.
                // "default-src 'none'" — pure JSON API, no HTML served; all resource loading blocked.
                // "frame-ancestors 'none'" — prevents iframe embedding (clickjacking mitigation).
                // Frontend (qleex-web) owns user-facing CSP via Next.js middleware.
                headers.contentSecurityPolicy { csp ->
                    csp.policyDirectives("default-src 'none'; frame-ancestors 'none'")
                }
                headers.permissionsPolicy { pp ->
                    pp.policy("camera=(), microphone=(), geolocation=()")
                }
                headers.referrerPolicy {
                    it.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN)
                }
            }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .exceptionHandling { ex ->
                ex.authenticationEntryPoint { _, response, _ ->
                    response.status = 401
                    response.contentType = MediaType.APPLICATION_JSON_VALUE
                    response.writer.write("""{"success":false,"data":null,"message":null,"error":"Unauthorized"}""")
                }
                ex.accessDeniedHandler { _, response, _ ->
                    response.status = 403
                    response.contentType = MediaType.APPLICATION_JSON_VALUE
                    response.writer.write("""{"success":false,"data":null,"message":null,"error":"Access denied"}""")
                }
            }
            .authorizeHttpRequests { auth ->
                if ((isE2e || isStaging) && testEnabled) {
                    // Resolve the real client IP via XFF/Forwarded (only trusts headers from configured
                    // trusted proxies). Prevents external callers from reaching /api/test/** behind a
                    // reverse proxy where remoteAddr is always the proxy's private IP. Belt-and-suspenders
                    // with profile gate: prod ignores app.test.enabled entirely.
                    auth.requestMatchers("/api/test/**").access { _, ctx ->
                        val clientIp = clientIpResolver.resolve(ctx.request)
                        AuthorizationDecision(isPrivateOrLoopback(clientIp))
                    }
                } else {
                    auth.requestMatchers("/api/test/**").denyAll()
                }
                auth
                    .requestMatchers("/.well-known/**").permitAll()
                    // Authenticated staff self-service password change — must be a real session,
                    // not the blanket /auth/** permitAll (security-layer 401, not an app 409).
                    // Declared BEFORE /auth/** since matchers evaluate in order.
                    .requestMatchers("/api/v1/auth/staff/password/change").authenticated()
                    .requestMatchers("/api/v1/auth/**").permitAll()
                    .requestMatchers("/api/v1/public/**").permitAll()
                    .requestMatchers("/api/v1/webhooks/**").permitAll()
                    // WS upgrade handshake carries no usable browser auth — the STOMP CONNECT
                    // frame does, enforced by JwtStompChannelInterceptor (the only gate).
                    .requestMatchers("/ws/**").permitAll()
                val swaggerOpen = environment.acceptsProfiles(Profiles.of("local", "e2e", "staging"))
                if (swaggerOpen) {
                    auth.requestMatchers("/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                } else {
                    auth.requestMatchers("/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml", "/swagger-ui/**", "/swagger-ui.html").hasAuthority("STAFF")
                }
                auth
                    // `/actuator/prometheus` sits with health/info rather than behind
                    // PERM_VIEW_ACTUATOR because Prometheus scrapes it machine-to-machine
                    // and cannot hold a 15-minute JWT. Requiring the permission did not
                    // make it private — it made it UNSCRAPEABLE: the scrape job
                    // (deploy/monitoring/prometheus/prometheus.yml, `backend:8080`, no
                    // credentials) got 401, `up{job="qleex-backend"}` sat at 0, and every
                    // alert rule in deploy/monitoring/prometheus/rules/ was silently dead.
                    //
                    // Its privacy comes from the network, at the same boundary that already
                    // protects health/info — TWO layers that must be kept in sync:
                    //   1. nginx `location ^~ /actuator/ { allow 127.0.0.1; deny all; }`
                    //      (deploy/nginx/qleex.conf) — the internet cannot reach it at all.
                    //   2. the container publishes 8080 on 127.0.0.1 ONLY
                    //      (docker-compose.prod.yml) — so the audience is the VM's loopback
                    //      plus the docker network, i.e. exactly Prometheus and the BFF.
                    // If either is ever relaxed, this line has to move back.
                    .requestMatchers("/actuator/health", "/actuator/info", "/actuator/prometheus").permitAll()
                    .requestMatchers("/actuator/**").hasAuthority("PERM_VIEW_ACTUATOR")
                    .requestMatchers("/api/v1/admin/**", "/api/v1/support/**").hasAuthority("STAFF")
                    .requestMatchers("/api/v1/app/**").authenticated()
                    .anyRequest().authenticated()
            }
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter::class.java)
            .addFilterBefore(rateLimitFilter, JwtAuthFilter::class.java)
            // Chain the pre-auth filters explicitly so the resolved order is unambiguous:
            // correlationId → staffIpAllowlist → rateLimit → jwtAuth. (staffIpAllowlist runs
            // pre-auth where the client IP is resolvable; correlationId first so the requestId
            // MDC is set before the allowlist audits a block.)
            .addFilterBefore(staffIpAllowlistFilter, RateLimitFilter::class.java)
            .addFilterBefore(correlationIdFilter, StaffIpAllowlistFilter::class.java)
            .build()
    }

    @Bean
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder(12)

    @Bean
    fun userDetailsService(): UserDetailsService =
        UserDetailsService { throw UsernameNotFoundException("JWT-only auth") }
}
