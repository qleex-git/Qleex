package com.qleex.auth.otp

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface OtpCodeRepository : JpaRepository<OtpCode, UUID> {

    fun findFirstByIdentifierAndTypeAndVerifiedAtIsNullOrderByCreatedAtDesc(
        identifier: String,
        type: OtpType,
    ): OtpCode?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OtpCode o WHERE o.identifier = :identifier AND o.type = :type AND o.verifiedAt IS NULL ORDER BY o.createdAt DESC LIMIT 1")
    fun findLatestUnverifiedForUpdate(
        @Param("identifier") identifier: String,
        @Param("type") type: OtpType,
    ): OtpCode?

    fun countByIdentifierAndTypeAndCreatedAtAfter(
        identifier: String,
        type: OtpType,
        since: Instant,
    ): Long

    fun findFirstByIdentifierAndTypeOrderByCreatedAtDesc(
        identifier: String,
        type: OtpType,
    ): OtpCode?

    /**
     * Удаляет OTP-коды, созданные ранее [cutoff]. Возвращает количество удалённых строк.
     * Используется RetentionScheduler — 152-ФЗ: PII (телефон/email) не должны храниться дольше необходимого.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM OtpCode o WHERE o.createdAt < :cutoff")
    fun deleteCreatedBefore(@Param("cutoff") cutoff: Instant): Int

    /**
     * Stage 3 review (security MEDIUM) — hard-delete OTP rows by identifier
     * (phone E.164 / email). Called from
     * [com.qleex.users.AccountDeletionService.finalizeOne] right after the
     * UserAuthIdentity rows are deleted: the identifier list comes from
     * the captured pre-deletion identities, so we know exactly which OTP
     * buckets belonged to the deleted user.
     *
     * Without this, the TTL-based [deleteCreatedBefore] reaper takes up to
     * 7 days to clear PII (raw phone / email in `identifier` column). 152-ФЗ
     * ст. 21 §1 requires immediate erasure on subject request.
     *
     * `clearAutomatically + flushAutomatically` matches the convention
     * established for the other bulk-DML repositories in the deletion path.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM OtpCode o WHERE o.identifier IN :identifiers")
    fun deleteByIdentifierIn(@Param("identifiers") identifiers: Collection<String>): Int
}
