package com.qleex.clientnotes

import com.fasterxml.jackson.databind.ObjectMapper
import com.qleex.TestSecurityArgumentResolver
import com.qleex.clientnotes.dto.UploadUrlResponse
import com.qleex.clientnotes.dto.VisitPhotoDto
import com.qleex.clientnotes.enums.VisitPhotoType
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.util.UUID

@WebMvcTest(VisitPhotoController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class VisitPhotoControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var visitPhotoService: VisitPhotoService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val photoId = UUID.fromString("00000000-0000-0000-0000-000000000700")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private val sample = VisitPhotoDto(
        id = photoId,
        bookingId = bookingId,
        type = VisitPhotoType.BEFORE,
        photoUrl = "https://cdn/photo.jpg",
        createdAt = Instant.parse("2025-06-01T00:00:00Z"),
    )

    @Test
    fun `POST upload-url returns 201 with upload URL`() {
        whenever(visitPhotoService.requestUpload(any(), eq(clientId), any()))
            .thenReturn(UploadUrlResponse(uploadUrl = "https://s3/upload", photoId = photoId))
        val body = ObjectMapper().writeValueAsString(
            mapOf("bookingId" to bookingId, "type" to "BEFORE", "contentType" to "image/jpeg"),
        )

        mockMvc.perform(
            post("/api/v1/app/masters/me/clients/$clientId/photos/upload-url")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(mockUser(role = Role.MASTER, userId = masterUserId)),
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.uploadUrl").value("https://s3/upload"))
            .andExpect(jsonPath("$.data.photoId").value(photoId.toString()))
    }

    @Test
    fun `POST confirm marks photo as uploaded`() {
        whenever(visitPhotoService.confirmUpload(any(), eq(clientId), eq(photoId))).thenReturn(sample)

        mockMvc.perform(
            post("/api/v1/app/masters/me/clients/$clientId/photos/$photoId/confirm")
                .with(mockUser(role = Role.MASTER, userId = masterUserId)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.id").value(photoId.toString()))
    }

    @Test
    fun `GET lists photos for client filtered by booking`() {
        whenever(visitPhotoService.listByClient(any(), eq(clientId), eq(bookingId))).thenReturn(listOf(sample))

        mockMvc.perform(
            get("/api/v1/app/masters/me/clients/$clientId/photos")
                .param("bookingId", bookingId.toString())
                .with(mockUser(role = Role.MASTER, userId = masterUserId)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").value(photoId.toString()))
    }

    @Test
    fun `GET lists photos without booking filter`() {
        whenever(visitPhotoService.listByClient(any(), eq(clientId), anyOrNull())).thenReturn(listOf(sample))

        mockMvc.perform(
            get("/api/v1/app/masters/me/clients/$clientId/photos")
                .with(mockUser(role = Role.MASTER, userId = masterUserId)),
        ).andExpect(status().isOk)
    }

    @Test
    fun `DELETE removes photo returns 204`() {
        mockMvc.perform(
            delete("/api/v1/app/masters/me/clients/$clientId/photos/$photoId")
                .with(mockUser(role = Role.MASTER, userId = masterUserId)),
        ).andExpect(status().isNoContent)

        verify(visitPhotoService).delete(any(), eq(clientId), eq(photoId))
    }

    @Test
    fun `endpoints are forbidden for CLIENT role`() {
        mockMvc.perform(
            get("/api/v1/app/masters/me/clients/$clientId/photos")
                .with(mockUser(role = Role.CLIENT)),
        ).andExpect(status().isForbidden)
    }
}
