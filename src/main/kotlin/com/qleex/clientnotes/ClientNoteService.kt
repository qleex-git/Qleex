package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.ClientNoteDto
import com.qleex.clientnotes.dto.TagDto
import com.qleex.clientnotes.dto.UpsertClientNoteDto
import com.qleex.clientnotes.entity.ClientNote
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class ClientNoteService(
    private val clientNoteRepository: ClientNoteRepository,
    private val clientTagAssignmentRepository: ClientTagAssignmentRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val userRepository: UserRepository,
    private val auditService: AuditService,
    private val clock: Clock,
) {
    @Transactional
    fun upsertNote(user: User, clientId: UUID, dto: UpsertClientNoteDto): ClientNoteDto {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found")

        if (!userRepository.existsById(clientId)) {
            throw NotFoundException("Client not found")
        }

        if (!bookingRepository.existsByMasterIdAndClientId(master.id!!, clientId)) {
            throw BusinessRuleException("No booking history with this client")
        }

        if (dto.note == null && dto.alert == null) {
            throw BusinessRuleException("At least note or alert must be provided")
        }

        val existing = clientNoteRepository.findByMasterIdAndClientId(master.id!!, clientId)
        val note = if (existing != null) {
            if (dto.note != null) existing.note = dto.note
            if (dto.alert != null) existing.alert = dto.alert.ifEmpty { null }
            existing.updatedAt = Instant.now(clock)
            clientNoteRepository.save(existing)
        } else {
            val client = userRepository.findById(clientId)
                .orElseThrow { NotFoundException("Client not found") }
            clientNoteRepository.save(
                ClientNote(
                    master = master,
                    client = client,
                    note = dto.note ?: "",
                    alert = dto.alert?.ifEmpty { null },
                    createdAt = Instant.now(clock),
                    updatedAt = Instant.now(clock),
                )
            )
        }

        auditService.log("CLIENT_NOTE_UPSERT", user.id, "CLIENT_NOTE", note.id.toString())

        val tags = clientTagAssignmentRepository.findAllByMasterIdAndClientId(master.id!!, clientId)
            .map { TagDto(id = it.tag.id!!, name = it.tag.name, color = it.tag.color) }

        return ClientNoteDto(
            clientId = clientId,
            note = note.note,
            alert = note.alert,
            tags = tags,
            updatedAt = note.updatedAt,
        )
    }

    fun getClientCard(user: User, clientId: UUID): ClientNoteDto? {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found")

        val note = clientNoteRepository.findByMasterIdAndClientId(master.id!!, clientId)
        val tags = clientTagAssignmentRepository.findAllByMasterIdAndClientId(master.id!!, clientId)
            .map { TagDto(id = it.tag.id!!, name = it.tag.name, color = it.tag.color) }

        if (note == null && tags.isEmpty()) return null

        return ClientNoteDto(
            clientId = clientId,
            note = note?.note ?: "",
            alert = note?.alert,
            tags = tags,
            updatedAt = note?.updatedAt ?: Instant.now(clock),
        )
    }

    fun getAllNotes(user: User): List<ClientNoteDto> {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found")

        val notes = clientNoteRepository.findAllByMasterIdOrderByUpdatedAtDesc(master.id!!)
        if (notes.isEmpty()) return emptyList()

        val clientIds = notes.map { it.client.id!! }
        val tagAssignments = clientTagAssignmentRepository
            .findAllByMasterIdAndClientIdIn(master.id!!, clientIds)
            .groupBy { it.client.id!! }

        return notes.map { note ->
            val tags = tagAssignments[note.client.id!!]
                ?.map { TagDto(id = it.tag.id!!, name = it.tag.name, color = it.tag.color) }
                ?: emptyList()

            ClientNoteDto(
                clientId = note.client.id!!,
                note = note.note,
                alert = note.alert,
                tags = tags,
                updatedAt = note.updatedAt,
            )
        }
    }

    @Transactional
    fun deleteNote(user: User, clientId: UUID) {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Master profile not found")

        val deleted = clientNoteRepository.deleteByMasterIdAndClientId(master.id!!, clientId)
        if (deleted == 0L) throw NotFoundException("Client note not found")

        auditService.log("CLIENT_NOTE_DELETED", user.id, "CLIENT_NOTE", clientId.toString())
    }
}
