package com.qleex.bookings

import com.qleex.TestSecurityArgumentResolver
import com.qleex.bookings.dto.BookingClientDto
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.BookingMasterDto
import com.qleex.bookings.dto.BookingServiceDto
import com.qleex.bookings.dto.CancellationInfoDto
import com.qleex.bookings.dto.RescheduleInfoDto
import com.qleex.bookings.dto.ReschedulePaymentAction
import com.qleex.bookings.dto.RescheduleResultDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.PagedResponse
import com.qleex.mockUser
import com.qleex.payments.dto.TipResultDto
import com.qleex.payments.enums.PaymentStatus
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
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

@WebMvcTest(BookingController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class BookingControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var bookingService: BookingService

    @MockitoBean lateinit var bookingLifecycleCommandService: BookingLifecycleCommandService

    @MockitoBean lateinit var rescheduleCommandService: RescheduleCommandService

    @MockitoBean lateinit var bookingMoveService: BookingMoveService

    @MockitoBean lateinit var walkInBookingService: WalkInBookingService

    @MockitoBean lateinit var bookingQueryService: BookingQueryService

    @MockitoBean lateinit var tipCommandService: TipCommandService

    @MockitoBean lateinit var iCalService: ICalService

    @MockitoBean lateinit var bookingRepository: com.qleex.bookings.repository.BookingRepository

    @MockitoBean lateinit var rescheduleSuggestionService: RescheduleSuggestionService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @MockitoBean lateinit var clientIpResolver: com.qleex.security.ClientIpResolver

    @MockitoBean lateinit var salonBookingService: com.qleex.salons.SalonBookingService

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun sampleBookingDto(status: BookingStatus = BookingStatus.PENDING) = BookingDto(
        id = bookingId, clientId = clientId, masterId = masterId,
        masterName = "Master", serviceId = serviceId, serviceTitle = "Haircut",
        startsAt = Instant.parse("2025-06-02T10:00:00Z"), endsAt = Instant.parse("2025-06-02T11:00:00Z"),
        status = status, cancelledBy = null, cancelReason = null, isLateCancellation = false,
        paymentStatus = null, depositConfirmationUrl = null,
        paymentMode = com.qleex.payments.enums.PaymentMode.DEPOSIT_PLUS_CASH,
        createdAt = Instant.parse("2025-06-01T12:00:00Z"),
        master = BookingMasterDto(id = masterId, displayName = "Master", avatarUrl = null, city = "Moscow", badges = emptyList()),
        service = BookingServiceDto(id = serviceId, title = "Haircut", durationMinutes = 60, price = 2000),
        cancellation = CancellationInfoDto(canCancelFree = false, freeUntil = null, message = ""),
        hasReview = false, canReview = false, canCancel = false, canBookAgain = false,
        hasTip = false, canTip = false, tipWindowEndsAt = null,
        canReschedule = false, reschedule = RescheduleInfoDto(false, null, "", null, null),
    )

    @Test
    fun `POST create booking returns 201`() {
        whenever(bookingService.createBooking(any(), any(), anyOrNull(), anyOrNull())).thenReturn(sampleBookingDto())

        mockMvc.perform(
            post("/api/v1/app/bookings")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"masterId":"$masterId","serviceId":"$serviceId","startsAt":"2099-06-02T10:00:00Z"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.id").value(bookingId.toString()))
            .andExpect(jsonPath("$.data.status").value("PENDING"))
            .andExpect(jsonPath("$.data.lateCancellation").value(false))
    }

    @Test
    fun `GET my bookings returns list`() {
        whenever(bookingQueryService.getMyBookings(any(), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(listOf(sampleBookingDto()))

        mockMvc.perform(get("/api/v1/app/bookings").with(mockUser(Role.CLIENT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].masterName").value("Master"))
    }

    @Test
    fun `GET booking by id returns booking`() {
        whenever(bookingQueryService.getBooking(any(), eq(bookingId))).thenReturn(sampleBookingDto())

        mockMvc.perform(get("/api/v1/app/bookings/$bookingId").with(mockUser(Role.CLIENT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.serviceTitle").value("Haircut"))
    }

    @Test
    fun `GET booking by id returns 404 when not found`() {
        whenever(bookingQueryService.getBooking(any(), eq(bookingId))).thenThrow(NotFoundException("Booking not found"))

        mockMvc.perform(get("/api/v1/app/bookings/$bookingId").with(mockUser(Role.CLIENT)))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `DELETE cancel booking returns 200`() {
        whenever(bookingLifecycleCommandService.cancelBooking(any(), eq(bookingId), any())).thenReturn(
            sampleBookingDto(BookingStatus.CANCELLED)
        )

        mockMvc.perform(
            delete("/api/v1/app/bookings/$bookingId")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"Changed plans"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.status").value("CANCELLED"))
    }

    @Test
    fun `POST confirm booking returns 200`() {
        whenever(bookingLifecycleCommandService.confirmBooking(any(), eq(bookingId))).thenReturn(
            sampleBookingDto(BookingStatus.CONFIRMED)
        )

        mockMvc.perform(post("/api/v1/app/bookings/$bookingId/confirm").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
    }

    @Test
    fun `POST confirm returns 409 when not PENDING`() {
        whenever(bookingLifecycleCommandService.confirmBooking(any(), eq(bookingId)))
            .thenThrow(BusinessRuleException("Only PENDING bookings can be confirmed"))

        mockMvc.perform(post("/api/v1/app/bookings/$bookingId/confirm").with(mockUser(Role.MASTER)))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("Only PENDING bookings can be confirmed"))
    }

    @Test
    fun `POST complete booking returns 200`() {
        whenever(bookingLifecycleCommandService.completeBooking(any(), eq(bookingId))).thenReturn(
            sampleBookingDto(BookingStatus.COMPLETED)
        )

        mockMvc.perform(post("/api/v1/app/bookings/$bookingId/complete").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.status").value("COMPLETED"))
    }

    @Test
    fun `POST no-show returns 200`() {
        whenever(bookingLifecycleCommandService.markNoShow(any(), eq(bookingId))).thenReturn(
            sampleBookingDto(BookingStatus.NO_SHOW)
        )

        mockMvc.perform(post("/api/v1/app/bookings/$bookingId/no-show").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.status").value("NO_SHOW"))
    }

    @Test
    fun `POST cancel as master returns 200`() {
        whenever(bookingLifecycleCommandService.cancelBooking(any(), eq(bookingId), any())).thenReturn(
            sampleBookingDto(BookingStatus.CANCELLED)
        )

        mockMvc.perform(post("/api/v1/app/bookings/$bookingId/cancel").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.status").value("CANCELLED"))
    }

    @Test
    fun `POST tip returns 200 with TipResultDto`() {
        val tipResult = TipResultDto(
            paymentId = UUID.randomUUID(),
            confirmationUrl = "https://securepay.tinkoff.ru/pay/tip",
            status = PaymentStatus.PENDING,
            amountRubles = 300,
        )
        whenever(tipCommandService.tipBooking(any(), eq(bookingId), any())).thenReturn(tipResult)

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/tip")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"amountRubles":300}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.amountRubles").value(300))
            .andExpect(jsonPath("$.data.confirmationUrl").value("https://securepay.tinkoff.ru/pay/tip"))
    }

    @Test
    fun `POST tip returns 409 for non-COMPLETED booking`() {
        whenever(tipCommandService.tipBooking(any(), eq(bookingId), any()))
            .thenThrow(BusinessRuleException("Tips allowed only for completed bookings"))

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/tip")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"amountRubles":100}""")
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("Tips allowed only for completed bookings"))
    }

    @Test
    fun `GET booking returns client data in response`() {
        val dto = sampleBookingDto(BookingStatus.CONFIRMED).copy(
            client = BookingClientDto(
                name = "Anna", avatarUrl = null, completedBookings = 3, noShowCount = 1,
                recentNoShowCount = 1, lateCancellationCount = 0,
                riskLevel = "NONE", signals = listOf("trusted_regular"), actionHint = null,
            )
        )
        whenever(bookingQueryService.getBooking(any(), eq(bookingId))).thenReturn(dto)

        mockMvc.perform(get("/api/v1/app/bookings/$bookingId").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.client.name").value("Anna"))
            .andExpect(jsonPath("$.data.client.completedBookings").value(3))
            .andExpect(jsonPath("$.data.client.riskLevel").value("NONE"))
            .andExpect(jsonPath("$.data.client.signals[0]").value("trusted_regular"))
    }

    // --- reschedule ---

    @Test
    fun `POST reschedule returns 200`() {
        val resultDto = RescheduleResultDto(
            newBooking = sampleBookingDto(),
            paymentAction = ReschedulePaymentAction.REFUNDED_AND_RECHARGED,
            depositMessage = "Dep refunded",
            refundExpected = true,
            requiresNewDeposit = true,
        )
        whenever(rescheduleCommandService.rescheduleBooking(any(), eq(bookingId), any())).thenReturn(resultDto)

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/reschedule")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"startsAt":"2099-06-02T10:00:00Z"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.paymentAction").value("REFUNDED_AND_RECHARGED"))
            .andExpect(jsonPath("$.data.refundExpected").value(true))
    }

    @Test
    fun `POST reschedule returns 409 for wrong status`() {
        whenever(rescheduleCommandService.rescheduleBooking(any(), eq(bookingId), any()))
            .thenThrow(BusinessRuleException("Cannot reschedule a booking with status COMPLETED"))

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/reschedule")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"startsAt":"2099-06-02T10:00:00Z"}""")
        )
            .andExpect(status().isConflict)
    }

    @Test
    fun `POST reschedule returns 404 when not found`() {
        whenever(rescheduleCommandService.rescheduleBooking(any(), eq(bookingId), any()))
            .thenThrow(NotFoundException("Booking not found"))

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/reschedule")
                .with(mockUser(Role.CLIENT))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"startsAt":"2099-06-02T10:00:00Z"}""")
        )
            .andExpect(status().isNotFound)
    }

    @Test
    fun `GET my bookings returns client data for master`() {
        val dto = sampleBookingDto().copy(
            client = BookingClientDto(
                name = null, avatarUrl = null, completedBookings = 0, noShowCount = 2,
                recentNoShowCount = 2, lateCancellationCount = 3,
                riskLevel = "HIGH", signals = listOf("frequent_no_show", "frequent_late_cancel"),
                actionHint = "Рекомендуем предоплату",
            )
        )
        whenever(bookingQueryService.getMyBookings(any(), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(listOf(dto))

        mockMvc.perform(get("/api/v1/app/bookings").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].client.riskLevel").value("HIGH"))
            .andExpect(jsonPath("$.data[0].client.actionHint").value("Рекомендуем предоплату"))
    }

    @Test
    fun `GET my bookings without paginated param returns legacy list`() {
        whenever(bookingQueryService.getMyBookings(any(), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(listOf(sampleBookingDto()))

        mockMvc.perform(get("/api/v1/app/bookings").with(mockUser(Role.CLIENT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").isArray)
            .andExpect(jsonPath("$.data[0].id").value(bookingId.toString()))

        verify(bookingQueryService).getMyBookings(any(), anyOrNull(), anyOrNull(), anyOrNull())
        verify(bookingQueryService, never()).getMyBookingsPaged(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `GET my bookings with paginated=true returns PagedResponse shape`() {
        val paged = PagedResponse(
            items = listOf(sampleBookingDto()),
            page = 0,
            size = 50,
            totalElements = 1,
            totalPages = 1,
            hasNext = false,
        )
        whenever(bookingQueryService.getMyBookingsPaged(any(), eq(0), eq(50), anyOrNull())).thenReturn(paged)

        mockMvc.perform(
            get("/api/v1/app/bookings")
                .param("paginated", "true")
                .with(mockUser(Role.CLIENT))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.items").isArray)
            .andExpect(jsonPath("$.data.items[0].id").value(bookingId.toString()))
            .andExpect(jsonPath("$.data.page").value(0))
            .andExpect(jsonPath("$.data.size").value(50))
            .andExpect(jsonPath("$.data.totalElements").value(1))
            .andExpect(jsonPath("$.data.totalPages").value(1))
            .andExpect(jsonPath("$.data.hasNext").value(false))

        verify(bookingQueryService, never()).getMyBookings(any(), anyOrNull(), anyOrNull(), anyOrNull())
        verify(bookingQueryService).getMyBookingsPaged(any(), eq(0), eq(50), anyOrNull())
    }
}
