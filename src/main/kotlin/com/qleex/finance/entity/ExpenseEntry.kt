package com.qleex.finance.entity

import com.qleex.finance.enums.ExpenseCategory
import com.qleex.masters.entity.MasterProfile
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

/**
 * #11 финмодуль — one money-out record for a master (rent, расходники, обучение, реклама, налог, …).
 * Money in kopecks (Long). `incurredAt` is when the expense happened (drives period/P&L filtering).
 * Master-scoped; hard-deletable (a mis-entry can be removed — it is not a ledger).
 */
@Entity
@Table(name = "expense_entries")
class ExpenseEntry(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @Column(name = "category", nullable = false)
    @Enumerated(EnumType.STRING)
    var category: ExpenseCategory,

    @Column(name = "amount_kopecks", nullable = false)
    var amountKopecks: Long,

    @Column(name = "incurred_at", nullable = false)
    var incurredAt: Instant,

    @Column(name = "note")
    var note: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
