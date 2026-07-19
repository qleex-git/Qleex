package com.qleex.support

import com.qleex.TestSecurityArgumentResolver
import com.qleex.admin.dto.AdminUserDtoAssembler
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.support.dto.*
import com.qleex.support.enums.*
import com.qleex.testUser
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.util.*

@WebMvcTest(SupportController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class SupportControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var bookingRepository: BookingRepository

    @MockitoBean lateinit var userRepository: UserRepository

    @MockitoBean lateinit var identityRepository: UserAuthIdentityRepository

    @MockitoBean lateinit var assembler: AdminUserDtoAssembler

    @MockitoBean lateinit var supportTicketService: SupportTicketService

    @MockitoBean lateinit var supportSalonService: SupportSalonService

    @MockitoBean lateinit var adminAuditService: com.qleex.audit.AdminAuditService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @MockitoBean lateinit var clock: java.time.Clock

    @BeforeEach
    fun stubClock() {
        // @MockitoBean returns null by default; any call path that resolves Instant.now(clock)
        // must see a real Instant, otherwise BookingDto.from NPEs at the `now` dereference.
        whenever(clock.instant()).thenReturn(Instant.now())
        whenever(clock.zone).thenReturn(java.time.ZoneOffset.UTC)
    }

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun setId(entity: Any, id: UUID) {
        val field = entity::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun sampleBooking(): Booking {
        val client = testUser()
        val master = MasterProfile(user = testUser(role = Role.MASTER), displayName = "Master", city = "Moscow")
        setId(master, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        val service = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(service, UUID.fromString("00000000-0000-0000-0000-000000000020"))
        val booking = Booking(
            client = client, master = master, service = service,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
        )
        setId(booking, UUID.fromString("00000000-0000-0000-0000-000000000040"))
        return booking
    }

    @Test
    fun `GET bookings returns paginated list`() {
        whenever(bookingRepository.findAll(any<Pageable>()))
            .thenReturn(PageImpl(listOf(sampleBooking())))

        mockMvc.perform(get("/api/v1/support/bookings").with(mockUser(role = Role.SUPPORT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].masterName").value("Master"))
    }

    @Test
    fun `GET users without query returns paginated users`() {
        val user = testUser(id = userId)
        whenever(userRepository.findAll(any<Pageable>())).thenReturn(PageImpl(listOf(user)))
        whenever(assembler.assemble(listOf(user))).thenReturn(listOf(
            com.qleex.admin.dto.AdminUserDto.from(user, emptyList()),
        ))

        mockMvc.perform(get("/api/v1/support/users").param("page", "1").param("size", "10")
            .with(mockUser(role = Role.SUPPORT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").value(userId.toString()))
    }

    @Test
    fun `GET users with query searches by identifier`() {
        val user = testUser(id = userId)
        val identity = UserAuthIdentity(
            user = user, provider = AuthProvider.PHONE,
            providerUserId = "+79991234567", verified = true,
        )
        whenever(identityRepository.findTop200ByProviderUserIdContainingIgnoreCaseOrderByCreatedAtDesc("7999"))
            .thenReturn(listOf(identity))
        whenever(assembler.assemble(listOf(user))).thenReturn(listOf(
            com.qleex.admin.dto.AdminUserDto.from(user, listOf(identity)),
        ))

        mockMvc.perform(get("/api/v1/support/users").param("q", "7999")
            .with(mockUser(role = Role.SUPPORT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].identifiers[0].value").value("+79991234567"))
    }

    @Test
    fun `GET users with negative page returns 400`() {
        mockMvc.perform(get("/api/v1/support/users").param("page", "-1")
            .with(mockUser(role = Role.SUPPORT)))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error").value("page must be >= 0, size must be >= 1"))
    }

    @Test
    fun `GET users with zero size returns 400`() {
        mockMvc.perform(get("/api/v1/support/users").param("size", "0")
            .with(mockUser(role = Role.SUPPORT)))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `GET users with large size is capped to 100`() {
        whenever(userRepository.findAll(any<Pageable>())).thenReturn(PageImpl(emptyList()))
        whenever(assembler.assemble(emptyList())).thenReturn(emptyList())

        mockMvc.perform(get("/api/v1/support/users").param("size", "999")
            .with(mockUser(role = Role.SUPPORT)))
            .andExpect(status().isOk)

        verify(userRepository).findAll(argThat<Pageable> { pageSize == 100 })
    }

    private val ticketId = UUID.fromString("00000000-0000-0000-0000-000000000100")
    private val replyId = UUID.fromString("00000000-0000-0000-0000-000000000200")
    private val supportUserId = UUID.fromString("00000000-0000-0000-0000-000000000003")

    private fun sampleTicketDto() = SupportTicketDto(
        id = ticketId, authorId = userId, authorName = "Client", authorRole = Role.CLIENT,
        bookingId = null, type = TicketType.GENERAL, status = TicketStatus.OPEN,
        category = TicketCategory.OTHER, severity = TicketSeverity.STANDARD,
        source = TicketSource.DIRECT, subject = null, replyCount = 1,
        lastReplyAt = Instant.parse("2025-06-01T10:00:00Z"), lastReplyPreview = "Hello",
        lastReplyByRole = Role.CLIENT, waitingFor = WaitingFor.SUPPORT,
        hasUnreadStaffReply = false,
        createdAt = Instant.parse("2025-06-01T10:00:00Z"),
        updatedAt = Instant.parse("2025-06-01T10:00:00Z"),
    )

    @Test
    fun `GET tickets returns filtered list`() {
        whenever(supportTicketService.listAllTickets(isNull(), isNull(), isNull(), isNull(), eq(0), eq(50)))
            .thenReturn(listOf(sampleTicketDto()))

        mockMvc.perform(get("/api/v1/support/tickets").with(mockUser(role = Role.SUPPORT)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").value(ticketId.toString()))
            .andExpect(jsonPath("$.data[0].waitingFor").value("SUPPORT"))
    }

    @Test
    fun `GET support tickets detail returns detail with internal notes`() {
        val detail = TicketDetailDto(
            ticket = sampleTicketDto(),
            replies = listOf(
                TicketReplyDto(
                    id = replyId, authorId = supportUserId, authorName = "Support",
                    authorRole = Role.SUPPORT, message = "Internal", isInternal = true,
                    createdAt = Instant.parse("2025-06-01T10:00:00Z"),
                ),
            ),
            booking = null,
        )
        whenever(supportTicketService.getTicketDetail(any(), eq(ticketId))).thenReturn(detail)

        mockMvc.perform(
            get("/api/v1/support/tickets/$ticketId")
                .with(mockUser(role = Role.SUPPORT, userId = supportUserId))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.replies[0].internal").value(true))
    }

    @Test
    fun `POST support ticket reply returns 201`() {
        val replyDto = TicketReplyDto(
            id = replyId, authorId = supportUserId, authorName = "Support",
            authorRole = Role.SUPPORT, message = "We are looking into it", isInternal = false,
            createdAt = Instant.parse("2025-06-01T11:00:00Z"),
        )
        whenever(supportTicketService.addReply(any(), eq(ticketId), any())).thenReturn(replyDto)

        mockMvc.perform(
            post("/api/v1/support/tickets/$ticketId/replies")
                .with(mockUser(role = Role.SUPPORT, userId = supportUserId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"message":"We are looking into it"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.message").value("We are looking into it"))
    }

    /**
     * The wire name of the internal-note flag, pinned. It is `internal` — the API strips the `is`
     * prefix from booleans — and the cost of getting it wrong is not a 400: an unknown key is ignored,
     * the flag defaults to false, and the "внутренняя заметка" is created as a reply the CLIENT reads.
     * qleex-web sent `isInternal` for exactly that reason until 2026-07-20.
     */
    @Test
    fun `POST support ticket reply honours the internal flag under its wire name`() {
        val replyDto = TicketReplyDto(
            id = replyId, authorId = supportUserId, authorName = "Support",
            authorRole = Role.SUPPORT, message = "Клиент уже жаловался", isInternal = true,
            createdAt = Instant.parse("2025-06-01T11:00:00Z"),
        )
        whenever(supportTicketService.addReply(any(), eq(ticketId), any())).thenReturn(replyDto)

        mockMvc.perform(
            post("/api/v1/support/tickets/$ticketId/replies")
                .with(mockUser(role = Role.SUPPORT, userId = supportUserId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"message":"Клиент уже жаловался","internal":true}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.internal").value(true))

        verify(supportTicketService).addReply(any(), eq(ticketId), argThat { effectiveIsInternal })
    }

    @Test
    fun `PATCH support ticket status changes status`() {
        val updated = sampleTicketDto().copy(status = TicketStatus.RESOLVED)
        whenever(supportTicketService.changeStatus(any(), eq(ticketId), eq(TicketStatus.RESOLVED)))
            .thenReturn(updated)

        mockMvc.perform(
            patch("/api/v1/support/tickets/$ticketId/status")
                .with(mockUser(role = Role.SUPPORT, userId = supportUserId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"status":"RESOLVED"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.status").value("RESOLVED"))
    }
}
