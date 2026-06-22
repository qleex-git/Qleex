package com.qleex.clientnotes.importing.repository

import com.qleex.users.entity.User
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.util.UUID

/**
 * Read-only dedup support for client import: given a set of normalized +7… phones, return those that
 * already belong to THIS master's clients (via a PHONE identity OR — for symmetry with the shipped
 * client search — a stub_phone_e164), so the import preview can propose LINK_EXISTING instead of
 * creating a duplicate. Scoped to the master: a global registered user the master has never served is
 * NOT returned. Tombstoned (merged-away) users are excluded.
 */
interface ImportDedupRepository : Repository<User, UUID> {
    @Query(
        nativeQuery = true,
        value = """
            SELECT uai.provider_user_id AS phone, u.id AS client_id
            FROM users u
            JOIN user_auth_identities uai ON uai.user_id = u.id AND uai.provider = 'PHONE'
            WHERE uai.provider_user_id IN (:phones)
              AND u.merged_into_user_id IS NULL
              AND (u.created_by_master_id = :masterId
                   OR EXISTS (SELECT 1 FROM bookings b WHERE b.master_id = :masterId AND b.client_id = u.id))
            UNION
            SELECT u.stub_phone_e164 AS phone, u.id AS client_id
            FROM users u
            WHERE u.stub_phone_e164 IN (:phones)
              AND u.merged_into_user_id IS NULL
              AND u.created_by_master_id = :masterId
        """,
    )
    fun findExistingClientPhones(
        @Param("masterId") masterId: UUID,
        @Param("phones") phones: Collection<String>,
    ): List<Array<Any>>
}
