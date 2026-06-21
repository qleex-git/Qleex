package com.qleex.admin

import com.qleex.admin.dto.AdminUserDto
import com.qleex.admin.dto.AdminUserDtoAssembler
import com.qleex.admin.dto.StatsDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.enums.ContactKind
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class AdminUserQueryService(
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val masterRepository: MasterProfileRepository,
    private val portfolioPhotoRepository: com.qleex.masters.repository.MasterPortfolioPhotoRepository,
    private val bookingRepository: BookingRepository,
    private val assembler: AdminUserDtoAssembler,
) {

    @Transactional(readOnly = true)
    fun getStats(): StatsDto = StatsDto(
        // T1.1 — exclude master-created STUB contacts (off-platform CRM rows, not platform accounts).
        totalUsers = userRepository.countByContactKindNot(ContactKind.STUB),
        totalMasters = masterRepository.count(),
        totalBookings = bookingRepository.count(),
        pendingBookings = bookingRepository.countByStatus(BookingStatus.PENDING),
    )

    @Transactional(readOnly = true)
    fun listUsers(
        page: Int,
        size: Int,
        role: com.qleex.users.enums.Role? = null,
        needsAttention: Boolean = false,
    ): List<AdminUserDto> {
        val pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))
        val usersPage = when {
            // needsAttention is a content-moderation queue replacement → master signals only;
            // ignore the role filter (these are masters by construction).
            needsAttention -> userRepository.findNeedingAttention(pageable)
            // T1.1 — exclude STUB contacts from the admin account list (default + role tabs); they are
            // off-platform CRM rows managed by the master, not platform accounts. needsAttention is
            // master-only by construction (stubs are CLIENT-role), so it needs no filter.
            role != null -> userRepository.findByRoleInAndContactKindNot(setOf(role), ContactKind.STUB, pageable)
            else -> userRepository.findByContactKindNot(ContactKind.STUB, pageable)
        }
        return assembler.assemble(usersPage.content)
    }

    /** Sidebar counters — pending moderation / unverified addresses / pending portfolio photos. */
    @Transactional(readOnly = true)
    fun getPendingCounts(): com.qleex.admin.dto.PendingCountsDto = com.qleex.admin.dto.PendingCountsDto(
        moderationPending = masterRepository.countByModerationStatus(
            com.qleex.masters.enums.MasterModerationStatus.PENDING,
        ),
        addressesNeedingVerification = masterRepository.countByAddressVerification(
            com.qleex.masters.enums.AddressVerificationStatus.NEEDS_VERIFICATION,
        ),
        portfolioPending = portfolioPhotoRepository.countByModerationStatus(
            com.qleex.masters.enums.ModerationStatus.PENDING,
        ),
    )

    @Transactional(readOnly = true)
    fun getUser(id: UUID): AdminUserDto {
        val user = userRepository.findById(id).orElseThrow { NotFoundException("User not found") }
        val identities = identityRepository.findAllByUserId(id)
        val master = masterRepository.findByUserId(id)
        return AdminUserDto.from(user, identities, master)
    }
}
