package com.qleex.common.config

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.core.env.Environment
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.urls")
data class AppUrlProperties(
    val clientBaseUrl: String = "http://localhost:3000",
    val masterBaseUrl: String = "http://localhost:3000",
    val adminBaseUrl: String = "http://localhost:3000",
    // Support sub-site (support.qleex.com). Blank → falls back to the admin host, so staff
    // confirm-email links keep working until a dedicated support host is configured.
    val supportBaseUrl: String = "",
) {
    private val log = LoggerFactory.getLogger(AppUrlProperties::class.java)

    @Autowired(required = false)
    private var environment: Environment? = null

    val client: String get() = clientBaseUrl.trim().removeSuffix("/")
    val master: String get() = masterBaseUrl.trim().removeSuffix("/")
    val admin: String get() = adminBaseUrl.trim().removeSuffix("/")
    val support: String get() = supportBaseUrl.trim().removeSuffix("/").ifBlank { admin }

    fun clientUrl(path: String): String = "$client${path.ensureLeadingSlash()}"
    fun masterUrl(path: String): String = "$master${path.ensureLeadingSlash()}"
    fun adminUrl(path: String): String = "$admin${path.ensureLeadingSlash()}"
    fun supportUrl(path: String): String = "$support${path.ensureLeadingSlash()}"

    private fun String.ensureLeadingSlash() = if (startsWith("/")) this else "/$this"

    @PostConstruct
    fun validate() {
        val activeProfiles = environment?.activeProfiles?.toSet()
            ?: System.getProperty("spring.profiles.active")?.split(",")?.map { it.trim() }?.toSet()
            ?: emptySet()
        val isLocalOrTest = activeProfiles.any { it in setOf("local", "test", "e2e") }

        listOf("client-base-url" to client, "master-base-url" to master, "admin-base-url" to admin)
            .forEach { (name, url) ->
                require(url.startsWith("http://") || url.startsWith("https://")) {
                    "app.urls.$name must start with http:// or https://"
                }
                require(!url.contains(" ")) {
                    "app.urls.$name must not contain spaces"
                }
            }

        if (!isLocalOrTest) {
            listOf("client-base-url" to client, "master-base-url" to master, "admin-base-url" to admin)
                .forEach { (name, url) ->
                    require(url.startsWith("https://")) {
                        "app.urls.$name must use https:// in production"
                    }
                    require(!url.contains("localhost")) {
                        "app.urls.$name contains localhost — likely misconfigured"
                    }
                }
        }

        log.info("App URLs configured: client={}, master={}, admin={}", client, master, admin)
    }
}
