package com.qleex.users.entity

import com.qleex.auth.AccountContext
import com.qleex.users.enums.AuthProvider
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
import jakarta.persistence.UniqueConstraint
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

    // `var` (was `val` pre-2026-05-13) so EmailManagementService can swap the address
    // during an email-change flow without deleting + recreating the row (preserves
    // createdAt and any FK references). Unique constraint
    // (provider, provider_user_id, account_context) catches accidental collisions
    // at SQL level. Other providers (PHONE / TELEGRAM / GOOGLE / APPLE) never mutate
    // this field — only EMAIL does, and only via the dedicated change flow.
    @Column(name = "provider_user_id", nullable = false)
    var providerUserId: String,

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
