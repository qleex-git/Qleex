package com.qleex.users

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.users.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * Atomic merge of ui_state JSONB diffs. Extracted from WhoamiController per
 * architecture rule «no method-level @Transactional on controllers».
 */
@Service
class UiStateService(
    private val userRepository: UserRepository,
    private val uiStateValidator: UiStateValidator,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
) {

    /**
     * Validate [rawPatch] against the allowlist + size cap, then SHALLOW-MERGE
     * into `users.ui_state` via PostgreSQL `jsonb || jsonb` (atomic — two
     * concurrent PATCHes with disjoint keys both land).
     *
     * Returns nothing — the caller refetches the user via the existing
     * findById path to get the merged row back into the JPA session.
     */
    @Transactional
    fun merge(userId: UUID, rawPatch: Map<String, Any?>): Map<String, Any?> {
        val patch = uiStateValidator.validate(rawPatch)
        val patchJson = objectMapper.writeValueAsString(patch)
        if (patchJson.toByteArray(Charsets.UTF_8).size > MAX_PATCH_BYTES) {
            throw BusinessRuleException("ui_state patch too large (max $MAX_PATCH_BYTES bytes)")
        }
        val updated = userRepository.mergeUiState(userId, patchJson)
        if (updated != 1) {
            throw IllegalStateException("ui_state merge affected $updated rows for $userId")
        }
        auditService.log(
            action = "UI_STATE_UPDATED",
            actorId = userId,
            entityType = "USER_PREFERENCE",
            entityId = patch.keys.joinToString(","),
        )
        return patch
    }

    companion object {
        // Same hard cap as the controller had — bounded by allowlist anyway.
        const val MAX_PATCH_BYTES = 4096
    }
}
