package com.qleex.reviews.entity

import jakarta.persistence.*
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "review_photos")
class ReviewPhoto(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "review_id", nullable = false)
    val review: Review,

    @Column(name = "photo_url", nullable = false)
    val photoUrl: String,

    @Column(name = "storage_key", nullable = false)
    val storageKey: String,

    @Column(name = "sort_order", nullable = false)
    val sortOrder: Int = 0,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
