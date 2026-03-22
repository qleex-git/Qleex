package com.qleex.masters

import com.qleex.masters.repository.MasterProfileRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class MasterActivityService(
    private val masterProfileRepository: MasterProfileRepository,
) {
    @Transactional
    fun touchLastActive(userId: UUID) {
        masterProfileRepository.updateLastActiveIfStale(userId)
    }
}
