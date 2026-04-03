package com.qleex.clientnotes

import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.CreateTagDto
import com.qleex.clientnotes.dto.TagDto
import com.qleex.clientnotes.dto.UpdateTagDto
import com.qleex.clientnotes.entity.ClientTagAssignment
import com.qleex.clientnotes.entity.MasterTag
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class MasterTagService(
    private val masterTagRepository: MasterTagRepository,
    private val clientTagAssignmentRepository: ClientTagAssignmentRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val userRepository: UserRepository,
) {
    companion object {
        const val MAX_TAGS_PER_MASTER = 50L
        const val MAX_TAGS_PER_CLIENT = 10L
    }

    @Transactional
    fun createTag(user: User, dto: CreateTagDto): TagDto {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        if (masterTagRepository.countByMasterId(master.id!!) >= MAX_TAGS_PER_MASTER) {
            throw BusinessRuleException("Максимум $MAX_TAGS_PER_MASTER меток на мастера")
        }

        if (masterTagRepository.existsByMasterIdAndName(master.id!!, dto.name.trim())) {
            throw BusinessRuleException("Метка с таким именем уже существует")
        }

        val nextOrder = masterTagRepository.findAllByMasterIdOrderBySortOrder(master.id!!).size
        val tag = masterTagRepository.save(
            MasterTag(
                master = master,
                name = dto.name.trim(),
                color = dto.color,
                sortOrder = nextOrder,
            )
        )

        return TagDto(id = tag.id!!, name = tag.name, color = tag.color)
    }

    fun getTags(user: User): List<TagDto> {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        return masterTagRepository.findAllByMasterIdOrderBySortOrder(master.id!!).map {
            TagDto(id = it.id!!, name = it.name, color = it.color)
        }
    }

    @Transactional
    fun updateTag(user: User, tagId: UUID, dto: UpdateTagDto): TagDto {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        val tag = masterTagRepository.findByIdAndMasterId(tagId, master.id!!)
            ?: throw NotFoundException("Метка не найдена")

        if (dto.name != null) {
            val trimmedName = dto.name.trim()
            if (trimmedName != tag.name && masterTagRepository.existsByMasterIdAndName(master.id!!, trimmedName)) {
                throw BusinessRuleException("Метка с таким именем уже существует")
            }
            tag.name = trimmedName
        }
        if (dto.color != null) tag.color = dto.color

        masterTagRepository.save(tag)

        return TagDto(id = tag.id!!, name = tag.name, color = tag.color)
    }

    @Transactional
    fun deleteTag(user: User, tagId: UUID) {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        val tag = masterTagRepository.findByIdAndMasterId(tagId, master.id!!)
            ?: throw NotFoundException("Метка не найдена")

        masterTagRepository.delete(tag) // CASCADE deletes assignments
    }

    @Transactional
    fun assignTag(user: User, clientId: UUID, tagId: UUID): TagDto {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        val client = userRepository.findById(clientId)
            .orElseThrow { NotFoundException("Клиент не найден") }

        if (!bookingRepository.existsByMasterIdAndClientId(master.id!!, clientId)) {
            throw BusinessRuleException("Нет истории записей с этим клиентом")
        }

        val tag = masterTagRepository.findByIdAndMasterId(tagId, master.id!!)
            ?: throw NotFoundException("Метка не найдена")

        if (clientTagAssignmentRepository.countByMasterIdAndClientId(master.id!!, clientId) >= MAX_TAGS_PER_CLIENT) {
            throw BusinessRuleException("Максимум $MAX_TAGS_PER_CLIENT меток на клиента")
        }

        // Idempotent: check if already assigned
        val existing = clientTagAssignmentRepository.findAllByMasterIdAndClientId(master.id!!, clientId)
        if (existing.any { it.tag.id == tagId }) {
            return TagDto(id = tag.id!!, name = tag.name, color = tag.color)
        }

        clientTagAssignmentRepository.save(
            ClientTagAssignment(
                master = master,
                client = client,
                tag = tag,
            )
        )

        return TagDto(id = tag.id!!, name = tag.name, color = tag.color)
    }

    @Transactional
    fun removeTag(user: User, clientId: UUID, tagId: UUID) {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        val deleted = clientTagAssignmentRepository.deleteByMasterIdAndClientIdAndTagId(master.id!!, clientId, tagId)
        if (deleted == 0L) throw NotFoundException("Привязка метки не найдена")
    }
}
