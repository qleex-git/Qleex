package com.qleex.users.entity

import com.qleex.auth.AccountContext
import com.qleex.users.enums.AuthProvider
import jakarta.persistence.*
import java.time.Instant
import java.util.UUID

@Entity
@Table(
    name = "user_auth_identities",
    uniqueConstraints = [UniqueConstraint(columnNames = ["provider", "provider_user_id", "account_context"])],
)
class UserAuthIdentity(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val provider: AuthProvider,

    @Column(name = "provider_user_id", nullable = false)
    val providerUserId: String,

    @Column(nullable = false)
    var verified: Boolean = false,

    @Enumerated(EnumType.STRING)
    @Column(name = "account_context", nullable = false)
    var accountContext: AccountContext = AccountContext.CLIENT,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
