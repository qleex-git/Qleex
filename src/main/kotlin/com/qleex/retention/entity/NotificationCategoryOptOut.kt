package com.qleex.retention.entity

import com.qleex.retention.enums.SuppressionCategory
import com.qleex.users.entity.User
import jakarta.persistence.*
import jakarta.persistence.FetchType.LAZY
import jakarta.persistence.GenerationType.UUID
import java.time.Instant
import java.util.UUID as JavaUUID

@Entity
@Table(name = "notification_category_opt_outs")
class NotificationCategoryOptOut(
    @ManyToOne(fetch = LAZY)
    @JoinColumn(name = "user_id")
    val user: User,

    @Enumerated(EnumType.STRING)
    val category: SuppressionCategory,

    @Column(name = "created_at")
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = UUID)
    val id: JavaUUID? = null,
)
