package com.qlee.users.repository

import com.qlee.users.entity.User
import com.qlee.users.enums.Role
import com.qlee.users.enums.UserStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

interface UserRepository : JpaRepository<User, UUID> {

    @Modifying
    @Transactional
    @Query("UPDATE User u SET u.role = :role WHERE u.id = :id")
    fun updateRole(@Param("id") id: UUID, @Param("role") role: Role): Int

    @Modifying
    @Transactional
    @Query("UPDATE User u SET u.status = :status WHERE u.id = :id")
    fun updateStatus(@Param("id") id: UUID, @Param("status") status: UserStatus): Int
}
