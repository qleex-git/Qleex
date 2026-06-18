package com.qleex.common

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.GlobalExceptionHandler
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.common.response.ErrorCode
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.web.bind.annotation.*

/**
 * Stub controller that throws specific exceptions for testing GlobalExceptionHandler.
 */
@RestController
@RequestMapping("/test-errors")
class ErrorStubController {

    data class ValidatedDto(@field:NotBlank val name: String?)

    @GetMapping("/not-found")
    fun notFound(): Nothing = throw NotFoundException("Entity not found")

    @GetMapping("/business-rule")
    fun businessRule(): Nothing = throw BusinessRuleException("Rule violated")

    @GetMapping("/business-rule-custom")
    fun businessRuleCustom(): Nothing = throw BusinessRuleException("OTP expired", ErrorCode.OTP_EXPIRED)

    @GetMapping("/business-rule-domain-throttle")
    fun businessRuleDomainThrottle(): Nothing =
        throw BusinessRuleException("Slow down", ErrorCode.EMAIL_DOMAIN_THROTTLED)

    @GetMapping("/business-rule-abuse-frozen")
    fun businessRuleAbuseFrozen(): Nothing =
        throw BusinessRuleException("Frozen", ErrorCode.EMAIL_ABUSE_FROZEN)

    @GetMapping("/bad-credentials")
    fun badCredentials(): Nothing = throw BadCredentialsException("Invalid token")

    @GetMapping("/generic")
    fun generic(): Nothing = throw RuntimeException("Something broke")

    @GetMapping("/sender-failure")
    fun senderFailure(): Nothing =
        throw com.qleex.auth.sender.SenderException("smsc_ru", "2", "smsc.ru error: authorise error")

    @PostMapping("/validation")
    fun validation(@Valid @RequestBody dto: ValidatedDto): ResponseEntity<ApiResponse<String>> =
        ResponseEntity.ok(ApiResponse.success(dto.name!!))
}

@WebMvcTest(ErrorStubController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandler::class)
class GlobalExceptionHandlerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @Test
    fun `NotFoundException returns 404 with NOT_FOUND errorCode`() {
        mockMvc.perform(get("/test-errors/not-found"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value("Entity not found"))
            .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"))
    }

    @Test
    fun `BusinessRuleException returns 409 with BUSINESS_RULE errorCode`() {
        mockMvc.perform(get("/test-errors/business-rule"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value("Rule violated"))
            .andExpect(jsonPath("$.errorCode").value("BUSINESS_RULE"))
    }

    @Test
    fun `BusinessRuleException with custom errorCode returns that code`() {
        mockMvc.perform(get("/test-errors/business-rule-custom"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value("OTP expired"))
            .andExpect(jsonPath("$.errorCode").value("OTP_EXPIRED"))
    }

    @Test
    fun `BusinessRuleException with EMAIL_DOMAIN_THROTTLED returns 429`() {
        // Rate-limit-shaped errors must surface as 429 so client retry
        // policies and Cloudflare back off correctly. PR-30 §9.2 review.
        mockMvc.perform(get("/test-errors/business-rule-domain-throttle"))
            .andExpect(status().isTooManyRequests)
            .andExpect(jsonPath("$.errorCode").value("EMAIL_DOMAIN_THROTTLED"))
    }

    @Test
    fun `BusinessRuleException with EMAIL_ABUSE_FROZEN returns 429`() {
        // Same posture as EMAIL_DOMAIN_THROTTLED — both belong to the
        // email-management defense chain and must agree on status code.
        mockMvc.perform(get("/test-errors/business-rule-abuse-frozen"))
            .andExpect(status().isTooManyRequests)
            .andExpect(jsonPath("$.errorCode").value("EMAIL_ABUSE_FROZEN"))
    }

    @Test
    fun `BadCredentialsException returns 401 with UNAUTHORIZED errorCode`() {
        mockMvc.perform(get("/test-errors/bad-credentials"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value("Invalid token"))
            .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"))
    }

    @Test
    fun `Generic exception returns 500 with INTERNAL_ERROR errorCode`() {
        mockMvc.perform(get("/test-errors/generic"))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value("Internal server error"))
            .andExpect(jsonPath("$.errorCode").value("INTERNAL_ERROR"))
    }

    @Test
    fun `SenderException returns 503 with PROVIDER_UNAVAILABLE and no raw provider text`() {
        // A provider-side OTP delivery failure (smsc.ru error_code 2, TG-Gateway
        // balance, transport timeout) is an upstream outage, not an app bug — it
        // must NOT surface as the opaque 500 the user reported. 503 lets the
        // client show "try again later" and alerting flag a dependency outage.
        mockMvc.perform(get("/test-errors/sender-failure"))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.errorCode").value("PROVIDER_UNAVAILABLE"))
            // Raw provider text ("authorise error") is logged server-side only.
            .andExpect(jsonPath("$.error").value("Не удалось отправить код — сервис отправки временно недоступен, попробуйте позже"))
    }

    @Test
    fun `Validation error returns 400 with VALIDATION_ERROR errorCode`() {
        mockMvc.perform(
            post("/test-errors/validation")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":""}""")
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").exists())
            .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
    }
}
