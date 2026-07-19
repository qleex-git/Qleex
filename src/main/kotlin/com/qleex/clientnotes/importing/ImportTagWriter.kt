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
        val known = existingByLowerName(masterId)
        if (!create) return ResolvedTags(known, 0, emptyList())

        var order = known.size
        var created = 0
        var attempted = 0
        val skippedByCap = mutableListOf<String>()

        for (name in wanted.distinctBy { it.lowercase() }) {
            if (name.isBlank() || name.lowercase() in known) continue
            // The per-master cap is shared with the interactive path: an import must not be a way to
            // get more tags than the UI allows. What it drops is REPORTED, not swallowed — the master
            // saw these names in the preview and would otherwise never learn they didn't arrive.
            if (known.size + created >= MasterTagService.MAX_TAGS_PER_MASTER) {
                skippedByCap += name
                continue
            }
            // Race-free insert: a concurrent import inserting the same name yields 0 rows here rather
            // than a constraint violation that would roll back the whole batch.
            attempted++
            created += masterTagRepository.insertIfAbsent(masterId, name, order++)
        }

        // Re-read whenever we tried to insert anything — keyed on ATTEMPTS, not on successes. A name
        // we lost the race for returns 0 rows, and skipping the re-read there would leave it out of
        // the map, so `assign` would silently not apply a tag that does exist.
        val byName = if (attempted > 0) existingByLowerName(masterId) else known
        return ResolvedTags(byName, created, skippedByCap)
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

    data class ResolvedTags(
        val byLowerName: Map<String, MasterTag>,
        val created: Int,
        /** Names the per-master cap refused — surfaced in the result so the master isn't left guessing. */
        val skippedByCap: List<String> = emptyList(),
    )
}
