package com.qleex.storage

import com.qleex.TestSecurityArgumentResolver
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@WebMvcTest(UploadController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class, UploadControllerTest.TestConfig::class)
@EnableConfigurationProperties(StorageProperties::class)
@TestPropertySource(properties = [
    "app.storage.endpoint=http://localhost:9000",
    "app.storage.region=us-east-1",
    "app.storage.access-key=test",
    "app.storage.secret-key=test",
    "app.storage.bucket=test",
    "app.storage.public-url=http://localhost:9000/test",
    "app.storage.cors-origins=*", // F91: satisfies the new @NotBlank guard.
    "app.storage.upload-rate-limit=5",
    "app.storage.upload-rate-limit-window-minutes=60",
])
class UploadControllerTest {

    @TestConfiguration
    class TestConfig {
        @Bean
        fun meterRegistry(): SimpleMeterRegistry = SimpleMeterRegistry()
    }

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var storageService: StorageService

    @MockitoBean
    private lateinit var jwtService: JwtService

    @MockitoBean
    private lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean
    private lateinit var rateLimitFilter: RateLimitFilter

    @MockitoBean
    private lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val url = "/api/v1/app/upload/presigned-url"

    private fun requestBody(contentType: String = "image/jpeg", fileSize: Long = 1024): String =
        """{"contentType":"$contentType","fileSize":$fileSize}"""

    @Test
    fun `valid request returns presigned url`() {
        whenever(storageService.generatePresignedUploadUrl(any(), eq("image/jpeg"), eq(1024L)))
            .thenReturn("https://s3.example.com/upload")
        whenever(storageService.getPublicUrl(any())).thenReturn("https://cdn.example.com/photo.jpg")

        mockMvc.perform(
            post(url)
                .with(mockUser())
                .contentType(MediaType.APPLICATION_JSON)
                .content(requestBody()),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.uploadUrl").value("https://s3.example.com/upload"))
            .andExpect(jsonPath("$.data.publicUrl").value("https://cdn.example.com/photo.jpg"))
            .andExpect(jsonPath("$.data.key").isNotEmpty)
    }

    @Test
    fun `invalid content type returns 409`() {
        mockMvc.perform(
            post(url)
                .with(mockUser())
                .contentType(MediaType.APPLICATION_JSON)
                .content(requestBody(contentType = "text/plain")),
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `file too large returns 409`() {
        mockMvc.perform(
            post(url)
                .with(mockUser())
                .contentType(MediaType.APPLICATION_JSON)
                .content(requestBody(fileSize = 21 * 1024 * 1024)), // over the 20 MB cap
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `invalid requests do not consume quota`() {
        whenever(storageService.generatePresignedUploadUrl(any(), any(), any()))
            .thenReturn("https://s3.example.com/upload")
        whenever(storageService.getPublicUrl(any())).thenReturn("https://cdn.example.com/photo.jpg")

        // Send 10 invalid requests (exceeds limit of 5)
        repeat(10) {
            mockMvc.perform(
                post(url)
                    .with(mockUser())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(requestBody(contentType = "text/plain")),
            )
                .andExpect(status().isConflict)
        }

        // Valid request should still pass (quota not consumed by invalid requests)
        mockMvc.perform(
            post(url)
                .with(mockUser())
                .contentType(MediaType.APPLICATION_JSON)
                .content(requestBody()),
        )
            .andExpect(status().isOk)
    }

    @Test
    fun `request at exact limit passes`() {
        whenever(storageService.generatePresignedUploadUrl(any(), any(), any()))
            .thenReturn("https://s3.example.com/upload")
        whenever(storageService.getPublicUrl(any())).thenReturn("https://cdn.example.com/photo.jpg")

        val userId = UUID.fromString("00000000-0000-0000-0000-000000000099")

        // Request #5 (at limit) should pass
        repeat(5) {
            mockMvc.perform(
                post(url)
                    .with(mockUser(userId = userId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(requestBody()),
            )
                .andExpect(status().isOk)
        }
    }

    @Test
    fun `request exceeding limit is blocked`() {
        whenever(storageService.generatePresignedUploadUrl(any(), any(), any()))
            .thenReturn("https://s3.example.com/upload")
        whenever(storageService.getPublicUrl(any())).thenReturn("https://cdn.example.com/photo.jpg")

        val userId = UUID.fromString("00000000-0000-0000-0000-000000000098")

        // Exhaust the limit
        repeat(5) {
            mockMvc.perform(
                post(url)
                    .with(mockUser(userId = userId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(requestBody()),
            )
                .andExpect(status().isOk)
        }

        // Request #6 should be blocked
        mockMvc.perform(
            post(url)
                .with(mockUser(userId = userId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(requestBody()),
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("Слишком много запросов на загрузку, попробуйте позже"))
    }

    @Test
    fun `different users have independent rate limits`() {
        whenever(storageService.generatePresignedUploadUrl(any(), any(), any()))
            .thenReturn("https://s3.example.com/upload")
        whenever(storageService.getPublicUrl(any())).thenReturn("https://cdn.example.com/photo.jpg")

        val user1 = UUID.fromString("00000000-0000-0000-0000-000000000097")
        val user2 = UUID.fromString("00000000-0000-0000-0000-000000000096")

        // Exhaust user1's limit
        repeat(5) {
            mockMvc.perform(
                post(url)
                    .with(mockUser(userId = user1))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(requestBody()),
            )
                .andExpect(status().isOk)
        }

        // user1 is blocked
        mockMvc.perform(
            post(url)
                .with(mockUser(userId = user1))
                .contentType(MediaType.APPLICATION_JSON)
                .content(requestBody()),
        )
            .andExpect(status().isConflict)

        // user2 still works
        mockMvc.perform(
            post(url)
                .with(mockUser(userId = user2))
                .contentType(MediaType.APPLICATION_JSON)
                .content(requestBody()),
        )
            .andExpect(status().isOk)
    }
}
