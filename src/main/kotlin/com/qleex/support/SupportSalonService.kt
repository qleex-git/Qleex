package com.qleex.support

import com.qleex.common.exception.NotFoundException
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.teamchat.TeamChatMessageDto
import com.qleex.salons.teamchat.TeamChatMessageRepository
import com.qleex.salons.teamchat.TeamChatThreadRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@Service
class SupportSalonService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val threadRepository: TeamChatThreadRepository,
    private val messageRepository: TeamChatMessageRepository,
) {

    fun getSalonDetail(salonId: UUID): SupportSalonDetailDto {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        val masters = salonMasterRepository.findAllBySalonId(salon.id!!)

        return SupportSalonDetailDto(
            id = salon.id!!,
            name = salon.name,
            ownerName = salon.owner.name,
            ownerId = salon.owner.id!!,
            logoUrl = salon.logoUrl,
            isActive = salon.isActive,
            deletionRequestedAt = salon.deletionRequestedAt,
            masterCount = masters.size,
            activeMasterCount = masters.count { it.isActive },
            masters = masters.map { SupportSalonMasterRow(it.id!!, it.displayName, it.isActive) },
            createdAt = salon.createdAt,
        )
    }

    fun getTeamChat(salonId: UUID, page: Int, size: Int): List<TeamChatMessageDto> {
        salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }
        val thread = threadRepository.findBySalonId(salonId) ?: return emptyList()
        val messages = messageRepository.findAllByThreadIdOrderByCreatedAtDesc(thread.id!!, PageRequest.of(page, size))

        return messages.reversed().map { msg ->
            TeamChatMessageDto(
                id = msg.id!!,
                senderName = msg.senderName,
                senderRole = msg.senderRole,
                message = msg.message,
                bookingRefId = msg.bookingRef?.id,
                bookingRefLabel = msg.bookingRef?.let { b ->
                    val clientName = b.client.name ?: "Клиент"
                    val time = b.startsAt.atZone(ZoneOffset.UTC).toLocalTime().toString().substring(0, 5)
                    "$clientName, $time"
                },
                isQuickAction = msg.isQuickAction,
                isMine = false, // support is read-only observer
                createdAt = msg.createdAt,
            )
        }
    }
}

data class SupportSalonDetailDto(
    val id: UUID,
    val name: String,
    val ownerName: String?,
    val ownerId: UUID,
    val logoUrl: String?,
    val isActive: Boolean,
    val deletionRequestedAt: Instant?,
    val masterCount: Int,
    val activeMasterCount: Int,
    val masters: List<SupportSalonMasterRow>,
    val createdAt: Instant,
)

data class SupportSalonMasterRow(
    val id: UUID,
    val displayName: String,
    val isActive: Boolean,
)
