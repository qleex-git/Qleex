package com.qleex.users.repository

import com.qleex.users.entity.UserSavedAddress
import com.qleex.users.enums.SavedAddressLabel
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface UserSavedAddressRepository : JpaRepository<UserSavedAddress, UUID> {
    fun findAllByUserIdOrderByCreatedAtDesc(userId: UUID): List<UserSavedAddress>
    fun findByIdAndUserId(id: UUID, userId: UUID): UserSavedAddress?
    fun findByUserIdAndLabel(userId: UUID, label: SavedAddressLabel): UserSavedAddress?
}
