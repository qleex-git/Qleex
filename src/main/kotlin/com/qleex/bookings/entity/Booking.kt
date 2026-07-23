package com.qleex.bookings.entity

import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.recurring.entity.RecurringBooking
import com.qleex.giftcards.entity.GiftCard
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.entity.ServiceVariant
import com.qleex.packages.entity.ClientPackage
import com.qleex.payments.enums.PaymentMode
import com.qleex.promo.entity.PromoCode
import com.qleex.salons.entity.SalonMaster
import com.qleex.users.entity.User
import jakarta.persistence.CascadeType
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
import jakarta.persistence.OneToMany
import jakarta.persistence.OrderBy
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "bookings")
class Booking(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id", nullable = false)
    val client: User,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "service_id", nullable = false)
    val service: MasterService,

    // var (not val): the MASTER in-place "move" (BookingMoveService) mutates these
    // directly under a pessimistic lock. Client reschedule still uses cancel+recreate
    // (RescheduleCommandService) for its payment/rescheduleCount semantics — it never
    // mutates these. The gist EXCLUDE constraint re-evaluates on UPDATE.
    @Column(name = "starts_at", nullable = false)
    var startsAt: Instant,

    @Column(name = "ends_at", nullable = false)
    var endsAt: Instant,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: BookingStatus = BookingStatus.PENDING,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var source: BookingSource = BookingSource.DIRECT,

    @Enumerated(EnumType.STRING)
    @Column(name = "cancelled_by")
    var cancelledBy: CancelledBy? = null,

    @Column(name = "cancel_reason")
    var cancelReason: String? = null,

    @Column(name = "is_late_cancellation", nullable = false)
    var isLateCancellation: Boolean = false,

    @Column(name = "cancelled_at")
    var cancelledAt: Instant? = null,

    // V23. Same rationale as cancelledAt: updated_at is bumped by unrelated edits,
    // so deposit-policy queries must filter on a timestamp that is set once at
    // the NO_SHOW transition and never mutated afterwards.
    @Column(name = "no_show_at")
    var noShowAt: Instant? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_mode", nullable = false)
    var paymentMode: PaymentMode = PaymentMode.DEPOSIT_PLUS_CASH,

    @Column(name = "service_price_snapshot_kopecks", nullable = false)
    val servicePriceSnapshotKopecks: Long = 0L,

    @Column(name = "deposit_percent_snapshot", nullable = false)
    val depositPercentSnapshot: Int = 20,

    // feature #1 «Депозит по риску» — the risk DECISION captured once at booking-create (null when the
    // deposit-risk feature was off). The CHARGED % is depositPercentSnapshot; these are its basis
    // (idempotent per booking + the master-facing CRM reliability signal).
    @Enumerated(EnumType.STRING)
    @Column(name = "risk_level")
    val riskLevel: com.qleex.deposit.DepositRiskLevel? = null,

    @Column(name = "deposit_required")
    val depositRequired: Boolean? = null,

    @Column(name = "recommended_deposit_percent")
    val recommendedDepositPercent: Int? = null,

    @Column(name = "reminder_24h_sent_at")
    var reminder24hSentAt: Instant? = null,

    @Column(name = "arrived_reminder_sent_at")
    var arrivedReminderSentAt: Instant? = null,

    @Column(name = "complete_reminder_sent_at")
    var completeReminderSentAt: Instant? = null,

    // Set once the review-request scheduler has handled this booking (sent, or
    // terminally suppressed). NULL = still eligible; quiet-hours leaves it NULL.
    @Column(name = "review_request_sent_at")
    var reviewRequestSentAt: Instant? = null,

    @Column(name = "arrived_at")
    var arrivedAt: Instant? = null,

    @Column(name = "completed_at")
    var completedAt: Instant? = null,

    @Column(name = "auto_completed_at")
    var autoCompletedAt: Instant? = null,

    @Column(name = "reschedule_count", nullable = false)
    var rescheduleCount: Int = 0,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "promo_code_id")
    var promoCode: PromoCode? = null,

    @Column(name = "discount_amount_kopecks", nullable = false)
    var discountAmountKopecks: Long = 0L,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "recurring_booking_id")
    var recurringBooking: RecurringBooking? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "variant_id")
    val variant: ServiceVariant? = null,

    @Column(name = "variant_name_snapshot")
    val variantNameSnapshot: String? = null,

    @Column(name = "client_request")
    val clientRequest: String? = null,

    @Column(name = "booking_number", nullable = false)
    var bookingNumber: Long = 0,

    @Column(name = "master_note")
    var masterNote: String? = null,

    @Column(name = "aftercare_sent_at")
    var aftercareSentAt: Instant? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "gift_card_id")
    var giftCard: GiftCard? = null,

    @Column(name = "gift_card_amount_kopecks")
    var giftCardAmountKopecks: Long = 0L,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_package_id")
    var clientPackage: ClientPackage? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "salon_master_id")
    var salonMaster: SalonMaster? = null,

    // Optional non-human resource (room / chair / equipment) this booking occupies.
    // Orthogonal to [salonMaster] — the same room serves different masters at different
    // times. Double-booking of a resource is guarded at the DB level by the partial
    // EXCLUDE constraint `no_resource_double_booking` (V87); nothing in the engine
    // has to police it. Null for every non-salon booking and for salon bookings that
    // do not pin a resource.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "salon_resource_id")
    var salonResource: com.qleex.salons.entity.SalonResource? = null,

    // B5 — Hibernate @Fetch(SUBSELECT) tells the persistence context: when a
    // batch of Booking entities triggers a lazy load of `serviceItems`, issue
    // ONE subselect query for all of them, not N. Combined with @EntityGraph
    // on the lifecycle-scheduler repository methods (which eager-load
    // service/master/master.user/client), this gives a strict 2-query plan
    // per scheduler tick instead of N+1. See also:
    // docs/audits/2026-05-21-pre-wave-baselines/booking-repo-fetch-cardinality.md
    //
    // Trade-off: SUBSELECT loads on first access to *any* serviceItems collection
    // in the persistence context, including paths that don't need it. For
    // booking-detail endpoints that read serviceItems anyway, this is free.
    // For endpoints that don't touch serviceItems (e.g. count queries), the
    // collection stays uninitialised until first access — so the SUBSELECT
    // simply doesn't fire.
    @OneToMany(mappedBy = "booking", cascade = [CascadeType.ALL], orphanRemoval = true, fetch = FetchType.LAZY)
    @org.hibernate.annotations.Fetch(org.hibernate.annotations.FetchMode.SUBSELECT)
    @OrderBy("sortOrder ASC")
    var serviceItems: MutableList<BookingServiceItem> = mutableListOf(),

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
