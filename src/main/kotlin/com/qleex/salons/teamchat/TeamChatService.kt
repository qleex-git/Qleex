package com.qleex.salons.teamchat

import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class TeamChatService(
    private val salonRepository: SalonRepository,
    private val threadRepository: TeamChatThreadRepository,
    private val messageRepository: TeamChatMessageRepository,
    private val bookingRepository: BookingRepository,
) {

    fun getMessages(user: User, page: Int, size: Int): List<TeamChatMessageDto> {
        val salon = findUserSalon(user)
        val thread = threadRepository.findBySalonId(salon.id!!) ?: return emptyList()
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
                    val time = b.startsAt.atZone(java.time.ZoneOffset.UTC)
                        .toLocalTime().toString().substring(0, 5)
                    "$clientName, $time"
                },
                isQuickAction = msg.isQuickAction,
                isMine = msg.sender.id == user.id,
                createdAt = msg.createdAt,
            )
        }
    }

    @Transactional
    fun sendMessage(user: User, dto: SendTeamMessageDto): TeamChatMessageDto {
        val salon = findUserSalon(user)
        val thread = threadRepository.findBySalonId(salon.id!!)
            ?: threadRepository.save(TeamChatThread(salon = salon))

        if (dto.message.isBlank()) throw BusinessRuleException("Сообщение не может быть пустым")
        if (dto.message.length > 2000) throw BusinessRuleException("Максимум 2000 символов")

        val isOwner = salon.owner.id == user.id
        val senderRole = if (isOwner) "OWNER" else "MASTER"

        val bookingRef = dto.bookingRefId?.let { refId ->
            bookingRepository.findById(refId).orElse(null)
                ?.takeIf { it.salonMaster?.salon?.id == salon.id }
        }

        val msg = messageRepository.save(
            TeamChatMessage(
                thread = thread,
                sender = user,
                senderName = user.name ?: "Участник",
                senderRole = senderRole,
                message = dto.message.trim(),
                bookingRef = bookingRef,
                isQuickAction = dto.quickAction != null,
            ),
        )

        return TeamChatMessageDto(
            id = msg.id!!,
            senderName = msg.senderName,
            senderRole = msg.senderRole,
            message = msg.message,
            bookingRefId = bookingRef?.id,
            bookingRefLabel = bookingRef?.let { b ->
                val clientName = b.client.name ?: "Клиент"
                val time = b.startsAt.atZone(java.time.ZoneOffset.UTC).toLocalTime().toString().substring(0, 5)
                "$clientName, $time"
            },
            isQuickAction = msg.isQuickAction,
            isMine = true,
            createdAt = msg.createdAt,
        )
    }

    // TODO: implement per-user read cursor (last_read_message_id) for real unread tracking
    fun getUnreadCount(user: User): Long {
        findUserSalon(user) // validate access
        return 0L // return 0 until read-tracking is implemented
    }

    private fun findUserSalon(user: User): com.qleex.salons.entity.Salon {
        // Owner path
        val owned = salonRepository.findByOwnerId(user.id!!)
        if (owned != null) return owned

        // Master path: find salon via master profile
        // For now, only owner can access
        throw NotFoundException("Салон не найден")
    }
}
