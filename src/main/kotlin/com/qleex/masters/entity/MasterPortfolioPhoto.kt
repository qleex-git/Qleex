package com.qleex.masters.entity

import com.qleex.masters.enums.ModerationStatus
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "master_portfolio_photos")
class MasterPortfolioPhoto(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @Column(nullable = false)
    val url: String,

    @Column(name = "storage_key")
    val storageKey: String? = null,

    @Column(name = "sort_order", nullable = false)
    var sortOrder: Int = 0,

    @Column(name = "thumbnail_url")
    var thumbnailUrl: String? = null,

    @Column(name = "medium_url")
    var mediumUrl: String? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "service_id")
    var service: MasterService? = null,

    // Auto-approve on upload is DELIBERATE (no pre-publication human queue):
    // content safety is enforced at attach time by S3ImageMagicBytesValidator
    // (rejects polyglots/non-images) plus the async ImageProcessingHandler, which
    // flips a photo to REJECTED on failure. PENDING exists for that re-review flow;
    // the read paths hide only REJECTED. If pre-publication moderation is ever
    // required, default this to PENDING and have public reads show APPROVED only.
    @Enumerated(EnumType.STRING)
    @Column(name = "moderation_status", nullable = false)
    var moderationStatus: ModerationStatus = ModerationStatus.APPROVED,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
