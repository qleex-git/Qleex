package com.qleex.users.entity

import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import jakarta.persistence.*
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "users")
class User(
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val role: Role,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: UserStatus = UserStatus.ACTIVE,

    var name: String? = null,

    @Column(name = "telegram_chat_id")
    var telegramChatId: Long? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
