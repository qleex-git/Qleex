package com.qleex.clientnotes.importing

import com.qleex.clientnotes.ClientTagAssignmentRepository
import com.qleex.clientnotes.MasterTagRepository
import com.qleex.clientnotes.MasterTagService
import com.qleex.clientnotes.entity.ClientTagAssignment
import com.qleex.clientnotes.entity.MasterTag
import com.qleex.masters.entity.MasterProfile
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Phase 2 — turns the category/tag column of an imported file into real [MasterTag]s.
 *
 * Separate from [MasterTagService] because the semantics are deliberately different: the interactive
 * API rejects a duplicate name (the master is creating something new and should be told it exists),
 * while an import must be idempotent — the same tag repeats on hundreds of rows and re-running the
 * import must not fail or duplicate.
 *
 * Creating tags is OPT-IN (the wizard shows the list and a checkbox): a mis-mapped free-text column
 * would otherwise silently fill the master's tag list with garbage that they then have to delete one
 * by one. Both platform caps still apply — per master and per client.
 */
@Service
class ImportTagWriter(
    private val masterTagRepository: MasterTagRepository,
    private val clientTagAssignmentRepository: ClientTagAssignmentRepository,
) {

    /** Existing tag names for this master, lower-cased → tag. Used to tell "new" from "known". */
    fun existingByLowerName(masterId: UUID): Map<String, MasterTag> =
        masterTagRepository.findAllByMasterIdOrderBySortOrder(masterId)
            .associateBy { it.name.lowercase() }

    /** Names in the file that this master does not have yet, in first-seen order. */
    fun newTagNames(masterId: UUID, wanted: Collection<String>): List<String> {
        val known = existingByLowerName(masterId).keys
        return wanted.asSequence()
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
            .filter { it.lowercase() !in known }
            .toList()
    }

    /**
     * Resolve every wanted name to a tag, creating the missing ones when [create] is set. Returns the
     * lower-cased-name → tag map to use while assigning, plus how many tags were actually created.
     */
    fun resolve(master: MasterProfile, wanted: Collection<String>, create: Boolean): ResolvedTags {
        val masterId = requireNotNull(master.id)
        val byName = existingByLowerName(masterId).toMutableMap()
        if (!create) return ResolvedTags(byName, 0)

        var order = byName.size
        var created = 0
        for (name in wanted.distinctBy { it.lowercase() }) {
            val key = name.lowercase()
            if (key in byName || name.isBlank()) continue
            // The per-master cap is shared with the interactive path: an import must not be a way to
            // get more tags than the UI allows.
            if (byName.size >= MasterTagService.MAX_TAGS_PER_MASTER) break
            byName[key] = masterTagRepository.save(
                MasterTag(master = master, name = name, color = null, sortOrder = order++),
            )
            created++
        }
        return ResolvedTags(byName, created)
    }

    /**
     * Assign [names] to one client, skipping unknown names (not created) and duplicates. Returns how
     * many assignments were added.
     */
    fun assign(master: MasterProfile, client: User, names: List<String>, tags: Map<String, MasterTag>): Int {
        if (names.isEmpty()) return 0
        val masterId = requireNotNull(master.id)
        val clientId = requireNotNull(client.id)

        val already = clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId)
            .mapNotNull { it.tag.id }
            .toMutableSet()
        var count = already.size
        var added = 0

        for (name in names) {
            val tag = tags[name.lowercase()] ?: continue // not created (checkbox off) → skip quietly
            val tagId = requireNotNull(tag.id)
            if (tagId in already) continue
            if (count >= MasterTagService.MAX_TAGS_PER_CLIENT) break
            clientTagAssignmentRepository.save(ClientTagAssignment(master = master, client = client, tag = tag))
            already += tagId
            count++
            added++
        }
        return added
    }

    data class ResolvedTags(val byLowerName: Map<String, MasterTag>, val created: Int)
}
