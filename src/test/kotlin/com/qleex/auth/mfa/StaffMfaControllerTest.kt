package com.qleex.auth.mfa

import com.qleex.auth.ReAuthService
import com.qleex.auth.dto.StaffMfaRegisterDto
import com.qleex.testUser
import com.qleex.users.enums.Role
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class StaffMfaControllerTest {

    @Mock private lateinit var staffMfaService: StaffMfaService
    @Mock private lateinit var reAuthService: ReAuthService

    private val controller by lazy { StaffMfaController(staffMfaService, reAuthService) }
    private val request: HttpServletRequest = mock()
    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val staff = testUser(id = userId, role = Role.ADMIN)

    @Test
    fun `first enrollment (not yet enrolled) does NOT require step-up`() {
        whenever(staffMfaService.isEnrolled(userId)).thenReturn(false)
        whenever(staffMfaService.startRegistration(eq(userId), any())).thenReturn("opts")

        controller.registerOptions(staff, request)

        verify(reAuthService, never()).requireStepUpFromRequest(any(), any(), any())
        verify(staffMfaService).startRegistration(eq(userId), any())
    }

    @Test
    fun `adding a passkey to an already-enrolled account requires step-up`() {
        whenever(staffMfaService.isEnrolled(userId)).thenReturn(true)
        whenever(staffMfaService.startRegistration(eq(userId), any())).thenReturn("opts")

        controller.registerOptions(staff, request)

        verify(reAuthService).requireStepUpFromRequest(eq(request), eq(userId), any())
    }

    @Test
    fun `register verify on an already-enrolled account requires step-up`() {
        whenever(staffMfaService.isEnrolled(userId)).thenReturn(true)

        controller.registerVerify(staff, StaffMfaRegisterDto(response = "{}", label = "k"), request)

        verify(reAuthService).requireStepUpFromRequest(eq(request), eq(userId), any())
    }
}
