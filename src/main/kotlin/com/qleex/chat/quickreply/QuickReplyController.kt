package com.qleex.chat.quickreply

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

data class QuickReplyDto(val id: String, val text: String, val isDefault: Boolean)
data class CreateQuickReplyDto(@field:NotBlank @field:Size(max = 1000) val text: String)

@Service
class QuickReplyService(private val repository: MasterQuickReplyRepository) {

    companion object {
        const val MAX_CUSTOM = 30
        // App-level defaults, merged ahead of custom ones. Synthetic ids so the client can render
        // them but they can't be deleted (no DB row).
        // Placeholders {имя}/{услуга}/{дата}/{время} are substituted client-side from the open
        // booking; unresolved tokens are stripped (never sent raw).
        val DEFAULTS = listOf(
            "Готова вас принять, {имя}! 💅",
            "Спасибо за запись на {услуга}!",
            "Подтверждаю: {услуга}, {дата} в {время}",
            "Опаздываете? Напишите, пожалуйста",
            "Можем перенести запись на другое время?",
            "Буду ждать вас {дата} 🙌",
        )
    }

    @Transactional(readOnly = true)
    fun list(masterId: UUID): List<QuickReplyDto> {
        val defaults = DEFAULTS.mapIndexed { i, t -> QuickReplyDto(id = "default-$i", text = t, isDefault = true) }
        val custom = repository.findAllByMasterIdOrderBySortOrderAscCreatedAtAsc(masterId)
            .map { QuickReplyDto(id = it.id!!.toString(), text = it.text, isDefault = false) }
        return defaults + custom
    }

    @Transactional
    fun create(master: User, text: String): QuickReplyDto {
        if (repository.countByMasterId(master.id!!) >= MAX_CUSTOM) {
            throw BusinessRuleException("Достигнут лимит шаблонов")
        }
        val saved = repository.save(MasterQuickReply(master = master, text = text.trim(), createdAt = Instant.now()))
        return QuickReplyDto(id = saved.id!!.toString(), text = saved.text, isDefault = false)
    }

    @Transactional
    fun delete(masterId: UUID, id: UUID) {
        val row = repository.findByIdAndMasterId(id, masterId) ?: throw NotFoundException("Шаблон не найден")
        repository.delete(row)
    }
}

@RestController
@RequestMapping("/api/v1/app/masters/me/quick-replies")
@PreAuthorize("hasRole('MASTER')")
class QuickReplyController(private val service: QuickReplyService) {

    @GetMapping
    fun list(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<QuickReplyDto>>> =
        ResponseEntity.ok(ApiResponse.success(service.list(user.id!!)))

    @PostMapping
    fun create(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateQuickReplyDto,
    ): ResponseEntity<ApiResponse<QuickReplyDto>> =
        ResponseEntity.ok(ApiResponse.success(service.create(user, dto.text)))

    @DeleteMapping("/{id}")
    fun delete(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<Nothing>> {
        service.delete(user.id!!, id)
        return ResponseEntity.ok(ApiResponse.success(null))
    }
}
