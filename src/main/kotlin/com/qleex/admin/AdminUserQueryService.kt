package com.qleex.admin

import com.qleex.admin.dto.AdminUserDto
import com.qleex.admin.dto.AdminUserDtoAssembler
import com.qleex.admin.dto.StatsDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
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
    private val bookingRepository: BookingRepository,
    private val assembler: AdminUserDtoAssembler,
) {

    @Transactional(readOnly = true)
    fun getStats(): StatsDto = StatsDto(
        totalUsers = userRepository.count(),
        totalMasters = masterRepository.count(),
        totalBookings = bookingRepository.count(),
        pendingBookings = bookingRepository.countByStatus(BookingStatus.PENDING),
    )

    @Transactional(readOnly = true)
    fun listUsers(page: Int, size: Int, role: com.qleex.users.enums.Role? = null): List<AdminUserDto> {
        val pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))
        val usersPage = if (role != null) {
            userRepository.findByRoleIn(setOf(role), pageable)
        } else {
            userRepository.findAll(pageable)
        }
        return assembler.assemble(usersPage.content)
    }

    @Transactional(readOnly = true)
    fun getUser(id: UUID): AdminUserDto {
        val user = userRepository.findById(id).orElseThrow { NotFoundException("User not found") }
        val identities = identityRepository.findAllByUserId(id)
        val master = masterRepository.findByUserId(id)
        return AdminUserDto.from(user, identities, master)
    }
}
