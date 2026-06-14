package com.qleex.salons.entity

import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.users.entity.User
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
@Table(name = "salons")
class Salon(
    @Column(nullable = false)
    var name: String,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_id", nullable = false)
    val owner: User,

    @Column(name = "logo_url")
    var logoUrl: String? = null,

    @Column(name = "primary_color")
    var primaryColor: String = "#000000",

    @Column
    var description: String? = null,

    @Column(name = "is_active", nullable = false)
    var isActive: Boolean = true,

    @Column(name = "deletion_requested_at")
    var deletionRequestedAt: Instant? = null,

    @Column(name = "deletion_finalized_at")
    var deletionFinalizedAt: Instant? = null,

    @Column(name = "deletion_previously_active")
    var deletionPreviouslyActive: Boolean? = null,

    @Column(name = "deletion_last_restored_at")
    var deletionLastRestoredAt: Instant? = null,

    @Column(name = "address")
    var address: String? = null,

    @Column(name = "short_address")
    var shortAddress: String? = null,

    @Column(name = "city")
    var city: String? = null,

    @Column(name = "latitude")
    var latitude: Double? = null,

    @Column(name = "longitude")
    var longitude: Double? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "precision_level", nullable = false)
    var precisionLevel: PrecisionLevel = PrecisionLevel.EXACT,

    @Enumerated(EnumType.STRING)
    @Column(name = "geo_source")
    var geoSource: GeoSource? = null,

    @Column(name = "geo_updated_at")
    var geoUpdatedAt: Instant? = null,

    @Column(name = "access_notes", columnDefinition = "jsonb")
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    var accessNotes: Map<String, Any?>? = null,

    @Column(name = "landmark")
    var landmark: String? = null,

    // Canonical address ids from DaData (FIAS GUID / KLADR) — de-dup + provider-independent key.
    @Column(name = "fias_id")
    var fiasId: String? = null,

    @Column(name = "kladr_id")
    var kladrId: String? = null,

    @Column(name = "confidence")
    var confidence: Double? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
