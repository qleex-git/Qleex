package com.qleex.chat.quickreply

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
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "master_quick_replies")
class MasterQuickReply(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_user_id", nullable = false)
    val master: User,

    @Column(nullable = false)
    var text: String,

    @Column(name = "sort_order", nullable = false)
    var sortOrder: Int = 0,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)

interface MasterQuickReplyRepository : JpaRepository<MasterQuickReply, UUID> {
    fun findAllByMasterIdOrderBySortOrderAscCreatedAtAsc(masterId: UUID): List<MasterQuickReply>
    fun findByIdAndMasterId(id: UUID, masterId: UUID): MasterQuickReply?
    fun countByMasterId(masterId: UUID): Long
}
