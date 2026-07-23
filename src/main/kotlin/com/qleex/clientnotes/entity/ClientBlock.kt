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
import java.util.UUID

/**
 * A master's block of a specific client from online self-booking (V88). Personal to
 * `(master, client)`; a salon owner's block also covers the client's salon self-bookings
 * (those land on the owner's profile). Walk-ins are master-initiated and NOT gated.
 */
@Entity
@Table(name = "client_blocks")
class ClientBlock(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id", nullable = false)
    val client: User,

    @Column
    var reason: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    // Set by ClientBlockService on re-block (reason is overwritten in place) — gives a
    // dispute trail «когда причину поменяли», which created_at alone can't (V92).
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
