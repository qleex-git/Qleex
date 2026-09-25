package com.qleex.security

import org.apache.catalina.connector.Connector
import org.apache.catalina.connector.Request
import org.apache.catalina.connector.Response
import org.apache.catalina.valves.RemoteIpValve
import org.apache.catalina.valves.ValveBase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean
import org.springframework.core.io.ClassPathResource
import java.util.Properties

/**
 * Клиентский IP (ключ rate-limit-а, allowlist сотрудников) не должен задаваться
 * самим клиентом через заголовок.
 *
 * До 2026-09-25 прод/стейджинг шли с `server.forward-headers-strategy: framework`:
 * Spring `ForwardedHeaderFilter` подменял `remoteAddr` на САМОЕ ЛЕВОЕ значение
 * `X-Forwarded-For` / `Forwarded: for=` — а его пишет клиент (nginx только
 * дописывает справа, `Forwarded` вообще пропускает как есть). Подставляя новый
 * «IP» в каждом запросе, можно было обойти все лимиты (в т.ч. перебор OTP) и
 * allowlist сотрудников. Теперь стратегия `native`: Tomcat [RemoteIpValve] идёт
 * справа налево и доверяет только `internal-proxies`.
 *
 * Тест гоняет запрос через ту же связку, что на проде (valve с настройками из
 * `application.yml` → [ClientIpResolver]).
 */
class ForwardedHeaderSpoofTest {

    private val base: Properties = yaml("application.yml")
    private val tomcatInternalProxies = base.getProperty("server.tomcat.remoteip.internal-proxies")
        .split(",").map { it.trim() }
    private val trustedProxies = generateSequence(0) { it + 1 }
        .map { base.getProperty("app.security.trusted-proxies[$it]") }
        .takeWhile { it != null }
        .map { it!!.trim() }
        .toList()

    private val resolver = ClientIpResolver(IpSecurityProperties(trustedProxies = trustedProxies))

    @Test
    fun `prod and staging use Tomcat native strategy, not the Spring filter`() {
        for (profile in listOf("application-prod.yml", "application-staging.yml")) {
            assertEquals("native", yaml(profile).getProperty("server.forward-headers-strategy"), profile)
        }
    }

    @Test
    fun `Tomcat internal proxies match app trusted proxies and exclude carrier-grade NAT`() {
        assertEquals(trustedProxies.toSet(), tomcatInternalProxies.toSet())
        assertFalse(tomcatInternalProxies.any { it.startsWith("100.64.") }, "CGN выдаётся абонентам в РФ")
    }

    @Test
    fun `XFF spoof prepended by client does not become the client IP`() {
        // nginx: proxy_add_x_forwarded_for → "<подделка клиента>, <настоящий IP>"
        assertEquals("203.0.113.7", resolveThroughProdChain("X-Forwarded-For" to "8.8.8.8, 203.0.113.7"))
    }

    @Test
    fun `client-supplied Forwarded header does not become the client IP`() {
        val ip = resolveThroughProdChain(
            "Forwarded" to "for=9.9.9.9",
            "X-Forwarded-For" to "203.0.113.7",
        )
        assertEquals("203.0.113.7", ip)
    }

    @Test
    fun `hostname in Forwarded is not treated as an IP`() {
        val ip = resolveThroughProdChain(
            "Forwarded" to "for=attacker-controlled.example",
            "X-Forwarded-For" to "203.0.113.7",
        )
        assertEquals("203.0.113.7", ip)
    }

    @Test
    fun `carrier-grade NAT client is the client, not a proxy`() {
        assertEquals("100.64.1.2", resolveThroughProdChain("X-Forwarded-For" to "8.8.8.8, 100.64.1.2"))
    }

    private fun resolveThroughProdChain(vararg headers: Pair<String, String>): String {
        var resolved: String? = null
        val valve = RemoteIpValve().apply {
            setInternalProxies(tomcatInternalProxies.joinToString(","))
            setRemoteIpHeader("X-Forwarded-For")
            setProtocolHeader("X-Forwarded-Proto")
            next = object : ValveBase() {
                override fun invoke(request: Request, response: Response?) {
                    resolved = resolver.resolve(request)
                }
            }
        }
        val request = Request(Connector(), org.apache.coyote.Request()).apply {
            remoteAddr = "127.0.0.1" // nginx на loopback
            for ((name, value) in headers) coyoteRequest.mimeHeaders.addValue(name).setString(value)
        }
        valve.invoke(request, null)
        return resolved!!
    }

    private fun yaml(name: String): Properties =
        YamlPropertiesFactoryBean().apply { setResources(ClassPathResource(name)) }.getObject()!!
}
