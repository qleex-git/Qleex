package com.qleex.notifications.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

/**
 * Account-level suppression entry — addresses we MUST NOT send email to.
 *
 * Maintained by us (not by Postbox — verified on 2026-05-09 that Postbox lacks
 * the SES-equivalent `PutSuppressedDestination` API). See the V42 migration
 * header for the full lifecycle / population model.
 *
 * The PK is the email itself, lowercased / trimmed at the writer side; the
 * V42 CHECK constraint enforces lowercase at the DB to make accidental
 * case-mismatch impossible. Audit-2026-05-09 Phase 7 part 2.
 */
@Entity
@Table(name = "email_suppression")
class EmailSuppression(
    @Id
    @Column(name = "email", nullable = false, length = 254)
    val email: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "reason", nullable = false, length = 32)
    val reason: Reason,

    @Column(name = "bounce_subtype", length = 64)
    val bounceSubtype: String? = null,

    @Column(name = "source_message_id", length = 128)
    val sourceMessageId: String? = null,

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "notes", length = 512)
    val notes: String? = null,
) {
    enum class Reason {
        /** Postbox `Bounce` event with `bounceType=Permanent`. */
        HARD_BOUNCE,

        /** Postbox `Complaint` event (any subtype). */
        COMPLAINT,

        /** Operator-inserted: GDPR/152-ФЗ unsubscribe-by-email, abuse report, etc. */
        MANUAL,
    }
}
