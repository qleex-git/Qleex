package com.qleex.users.entity

import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.users.enums.SavedAddressLabel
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
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

/**
 * A client's own saved Home / Work / Other address. Never leaves the
 * owner's session — privacy contract enforced by Repository queries
 * keyed on `userId` and by the lack of any cross-user serialization
 * (see docs/location-surface-audit.md).
 */
@Entity
@Table(name = "user_saved_addresses")
class UserSavedAddress(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var label: SavedAddressLabel,

    @Column
    var title: String? = null,

    @Column(nullable = false)
    var address: String,

    @Column(name = "short_address")
    var shortAddress: String? = null,

    @Column(nullable = false)
    var latitude: Double,

    @Column(nullable = false)
    var longitude: Double,

    @Enumerated(EnumType.STRING)
    @Column(name = "precision_level", nullable = false)
    var precisionLevel: PrecisionLevel = PrecisionLevel.EXACT,

    @Enumerated(EnumType.STRING)
    @Column(name = "geo_source")
    var geoSource: GeoSource? = null,

    @Column(name = "access_notes", columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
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
