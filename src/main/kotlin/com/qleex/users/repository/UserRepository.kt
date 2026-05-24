package com.qleex.users.repository

import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

interface UserRepository : JpaRepository<User, UUID> {

    // clearAutomatically + flushAutomatically — Hibernate L1-cache fix. Без них
    // managed entity, загруженная вызывающим кодом перед updateRole(), остаётся
    // в session с прежним значением role; следующий findById() возвращает её же
    // → admin-API отвечает СТАРОЙ ролью клиенту. Audit-2026-05-09 finding B2.
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("UPDATE User u SET u.role = :role WHERE u.id = :id")
    fun updateRole(@Param("id") id: UUID, @Param("role") role: Role): Int

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("UPDATE User u SET u.status = :status WHERE u.id = :id")
    fun updateStatus(@Param("id") id: UUID, @Param("status") status: UserStatus): Int

    @Query("SELECT u FROM User u WHERE u.status = 'PENDING_DELETION' AND u.deletionRequestedAt < :cutoff")
    fun findExpiredPendingDeletion(@Param("cutoff") cutoff: Instant, pageable: Pageable): Page<User>

    fun countByRole(role: Role): Long

    // Replaces `findAll().filter { it.role in roles }` in digest schedulers
    // (ModerationDigestScheduler, TicketDigestScheduler). At table size this
    // loaded every user into JVM heap once per day. Targeted by role(s) at
    // SQL layer instead.
    fun findByRoleIn(roles: Collection<Role>): List<User>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): User?
}
