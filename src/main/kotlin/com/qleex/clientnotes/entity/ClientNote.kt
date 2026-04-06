package com.qleex.clientnotes.entity

import com.qleex.masters.entity.MasterProfile
import com.qleex.users.entity.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Entity
@Table(name = "client_notes")
class ClientNote(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id", nullable = false)
    val client: User,

    @Column(nullable = false)
    var note: String,

    @Column
    var alert: String? = null,

    @Column
    var birthday: LocalDate? = null,

    @Column(name = "internal_rating")
    var internalRating: Short? = null,

    @Column(name = "referral_source")
    var referralSource: String? = null,

    @Column
    var formula: String? = null,

    @Column(name = "formula_updated_at")
    var formulaUpdatedAt: Instant? = null,

    @Column(name = "last_birthday_greeting_year")
    var lastBirthdayGreetingYear: Int? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
