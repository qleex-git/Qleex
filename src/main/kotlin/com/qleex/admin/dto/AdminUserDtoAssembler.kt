package com.qleex.admin.dto

import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserAuthIdentityRepository
import org.springframework.stereotype.Component

@Component
class AdminUserDtoAssembler(
    private val identityRepository: UserAuthIdentityRepository,
    private val masterRepository: MasterProfileRepository,
) {
    fun assemble(users: List<User>): List<AdminUserDto> {
        if (users.isEmpty()) return emptyList()
        val userIds = users.map { it.id!! }.distinct()
        val identitiesMap = identityRepository.findAllByUserIdIn(userIds).groupBy { it.user.id!! }
        val mastersMap = masterRepository.findAllByUserIdIn(userIds).associateBy { it.user.id!! }
        return users.map { user ->
            AdminUserDto.from(user, identitiesMap[user.id!!].orEmpty(), mastersMap[user.id!!])
        }
    }
}
