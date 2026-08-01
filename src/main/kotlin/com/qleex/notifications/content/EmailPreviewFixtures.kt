package com.qleex.notifications.content

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Deterministic seed data for every email template, shared between [EmailPreviewController]
 * and the snapshot test suite.
 *
 *  - Same fixtures power both: a snapshot diff in CI matches what an operator sees in a browser
 *    via `/internal/email-preview/{template}`.
 *  - All values are HTML-safe and policy-compliant by construction:
 *      • Phone numbers come pre-masked (`+7 (***) 123-45-67`) per `legal-full-plan.md`.
 *      • Names are visibly fake (`Анна Тестова`, `Тестовый Мастер`) — no real PII risk if a
 *        screenshot ends up in a runbook.
 *      • Addresses + emails point to `qleex.com` controlled hosts.
 *  - `Clock.fixed` is used by the snapshot test to keep `formatDateTime` output stable; the
 *    preview controller simply uses the system clock — operators care more about the layout
 *    than absolute timestamps.
 */
object EmailPreviewFixtures {
    val FIXED_INSTANT: Instant = Instant.parse("2026-05-15T14:30:00Z")
    val FIXED_CLOCK: Clock = Clock.fixed(FIXED_INSTANT, ZoneId.of("Europe/Moscow"))
    val FIXED_DELIVERY_ID: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555")

    private val MOSCOW = ZoneId.of("Europe/Moscow")
    private val DATE_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withLocale(Locale.forLanguageTag("ru"))
    private val OLD_INSTANT: Instant = FIXED_INSTANT.plusSeconds(86_400) // +24h
    private val NEW_INSTANT: Instant = FIXED_INSTANT.plusSeconds(86_400 + 3 * 3600) // +27h

    private fun fmt(instant: Instant): String =
        ZonedDateTime.ofInstant(instant, MOSCOW).format(DATE_FMT)

    // `reasonForReceipt` is no longer in this map: PR-32 §7.1 makes
    // EmailTemplateRenderer auto-inject it from `footer.reason.<category>` per
    // template. Fixtures that need a category-specific override (none today;
    // gift-card-activated is now covered by the GIFT_CARD_RECIPIENT category
    // mapping in PurposeCategory.TEMPLATE_CATEGORIES) can still add it via the
    // per-template branch in `modelFor`.
    private val FOOTER_COMMON: Map<String, Any?> = mapOf(
        "manageUrl" to "https://qleex.com/notifications/preferences",
        "manageLabel" to "Настроить уведомления",
        "legalEntityName" to "ООО «Кликс»",
        "legalEntityInn" to "7723456789",
        "legalEntityOgrn" to "1167746543210",
        // 13 цифр → «ОГРН»: фикстура намеренно описывает ЮРЛИЦО, чтобы превью
        // показывало и вторую ветку подписи. Прод-значение — 15-значный ОГРНИП.
        "legalEntityOgrnLine" to "ОГРН 1167746543210",
        "legalEntityAddress" to "Россия, 125009, Москва, ул. Тверская, д. 1, оф. 12",
        "supportEmail" to "support@qleex.com",
        "privacyUrl" to "https://qleex.com/legal/privacy",
        "termsUrl" to "https://qleex.com/legal/terms",
    )

    private val FOOTER_COMMON_EN: Map<String, Any?> = FOOTER_COMMON + mapOf(
        "manageLabel" to "Manage notifications",
        "legalEntityAddress" to "Russia, 125009, Moscow, 1 Tverskaya St., suite 12",
    )

    /**
     * Returns a fully-populated render model for [template]. Throws on unknown template names
     * — keeps the preview controller and the snapshot suite honest about the template list.
     */
    fun seedModel(template: String, locale: Locale, role: String): Map<String, Any?> {
        val footer = if (locale.language == "en") FOOTER_COMMON_EN else FOOTER_COMMON
        val base = footer.toMutableMap()
        when (template) {
            // 2026-05-22 Phase C: per-staff-sub-site variants (admin /
            // support) routed by Origin host at send time. Same fixture data.
            "otp-login", "otp-login-admin", "otp-login-support", "otp-login-master" -> {
                base["heading"] = "" // unused — template uses #{otpLogin.heading}
                base["code"] = "634892"
                base["ttlText"] = if (locale.language == "en")
                    "The code is valid for 5 minutes."
                else "Код действует 5 минут."
            }
            "booking-confirmed" -> {
                base["heading"] = if (locale.language == "en") "Your booking is confirmed"
                else "Запись подтверждена"
                base["intro"] = if (locale.language == "en")
                    "Your master is looking forward to seeing you."
                else "Мастер ждёт вас."
                base["serviceName"] = "Стрижка + укладка"
                base["masterDisplayName"] = "Анна Тестова"
                base["startsAt"] = fmt(FIXED_INSTANT)
                base["ctaUrl"] = "https://qleex.com/bookings/preview"
                base["ctaLabel"] = if (locale.language == "en") "View booking" else "Посмотреть запись"
            }
            "booking-created" -> {
                base["heading"] = "У вас новая бронь"
                base["intro"] = "Клиент только что забронировал у вас услугу. Загляните в расписание, чтобы быть в курсе. Хорошего дня и плодотворной работы!"
                base["serviceName"] = "Маникюр классический"
                base["clientDisplayName"] = "Иван Тестов"
                base["startsAt"] = fmt(FIXED_INSTANT)
                base["ctaUrl"] = "https://qleex.com/master/bookings/preview"
                base["ctaLabel"] = "Подтвердить"
            }
            // 2026-05-22 split: handler routes BOOKING_CANCELLED to the
            // OTHER party (client cancelled → master, master cancelled →
            // client). Preview fixture inverts cancelledBy* booleans based
            // on recipient role so each variant shows the "other party
            // cancelled" intro that would fire in production.
            "booking-cancelled", "booking-cancelled-master" -> {
                val recipientIsMaster = (role == "MASTER")
                base["cancelledByClient"] = recipientIsMaster
                base["cancelledByMaster"] = !recipientIsMaster
                base["cancelledBySystem"] = false
                base["cancelledByUnknown"] = false
                base["hasCancelReason"] = true
                base["cancelReason"] = "Срочные обстоятельства"
                base["serviceName"] = "Окрашивание волос"
                base["startsAt"] = fmt(FIXED_INSTANT)
                base["cancelledByText"] = if (recipientIsMaster) "Отменено клиентом" else "Отменено мастером"
                base["ctaUrl"] = "https://qleex.com/bookings"
                base["ctaLabel"] = if (recipientIsMaster) "Открыть расписание" else "Найти другое время"
            }
            "booking-completed" -> {
                base["heading"] = "Спасибо за визит"
                base["intro"] = "Надеемся, всё прошло замечательно. Поделитесь впечатлениями — это очень помогает мастеру и другим клиентам. До встречи в следующий раз!"
                base["serviceName"] = "Массаж лица"
                base["masterDisplayName"] = "Ольга Тестова"
                base["ctaUrl"] = "https://qleex.com/bookings/preview/review"
                base["ctaLabel"] = "Оставить отзыв"
            }
            // 2026-05-22 split: reschedule fires for BOTH client + master.
            // Same fixture data; only Layout + intro phrasing differ
            // (template-side via `isClient` Show/Hide + Layout class).
            "booking-rescheduled", "booking-rescheduled-master" -> {
                base["isClient"] = (role != "MASTER")
                base["masterDisplayName"] = "Анна Тестова"
                base["serviceName"] = "Депиляция"
                base["oldStartsAt"] = fmt(OLD_INSTANT)
                base["newStartsAt"] = fmt(NEW_INSTANT)
                base["ctaUrl"] = "https://qleex.com/bookings/preview"
                base["ctaLabel"] = "Открыть бронь"
            }
            // 2026-05-22 split: client → light `reminder-24h`,
            // master → dark `reminder-24h-master`. Same fixture data.
            "reminder-24h", "reminder-24h-master" -> {
                base["isClient"] = (role != "MASTER")
                base["serviceName"] = "Бровист — окрашивание + коррекция"
                base["counterpartyLabel"] = if (role == "MASTER") "Клиент" else "Мастер"
                base["counterpartyDisplayName"] = if (role == "MASTER") "Иван Тестов" else "Анна Тестова"
                base["startsAt"] = fmt(FIXED_INSTANT)
                base["ctaUrl"] = "https://qleex.com/bookings/preview"
                base["ctaLabel"] = "Открыть бронь"
            }
            "review-created" -> {
                // heading + intro live in i18n. {0}=serviceName.
                base["serviceName"] = "Маникюр классический"
                base["clientDisplayName"] = "Иван Тестов"
                base["ratingStars"] = "★★★★★"
                base["reviewSnippet"] = "Очень довольна, всё прошло прекрасно. Рекомендую!"
                base["ctaUrl"] = "https://qleex.com/master/reviews/preview"
                base["ctaLabel"] = "Посмотреть отзыв"
            }
            "account-welcome-master" -> {
                // Отдельная фикстура, а не общая с клиентской: у мастера свой сценарий —
                // довести профиль до состояния, в котором его находят в каталоге.
                base["heading"] = "Профиль мастера создан"
                base["intro"] = "Осталось немного: пока в профиле нет услуг и расписания, " +
                    "клиенты не увидят вас в поиске. Ниже — что сделать, чтобы появились первые записи."
                base["userDisplayName"] = "Анна"
                base["ctaUrl"] = "https://master.qleex.com/onboarding"
                base["ctaLabel"] = "Перейти в кабинет"
            }
            "account-welcome", "account-welcome-admin" -> {
                base["heading"] = "Рады видеть вас в Qleex!"
                base["intro"] = "Теперь все проверенные мастера индустрии красоты в одном месте. Найдите подходящего, посмотрите портфолио и забронируйте в один клик. Если что-то непонятно — мы всегда рядом. Удачи!"
                base["userDisplayName"] = "Иван"
                base["ctaUrl"] = "https://qleex.com/masters"
                base["ctaLabel"] = "Найти мастера"
            }
            "payment-receipt" -> {
                base["heading"] = "Спасибо за оплату"
                base["intro"] = "Чек о платеже сформирован. Фискальные данные доступны по ссылке ниже."
                base["amount"] = "3 500,00"
                base["currencyLabel"] = "₽"
                base["paidAt"] = fmt(FIXED_INSTANT)
                base["maskedPayment"] = "Visa **** 1234"
                base["serviceName"] = "Маникюр + покрытие"
                base["masterDisplayName"] = "Анна Тестова"
                base["fiscalReceiptUrl"] = "https://ofd.qleex.com/receipt/preview"
                base["ctaUrl"] = "https://qleex.com/bookings/preview"
                base["ctaLabel"] = "Открыть запись"
            }
            "refund-receipt" -> {
                base["heading"] = "Возврат обработан"
                base["intro"] = "Средства вернутся на карту в течение 1-3 рабочих дней."
                base["amount"] = "3 500,00"
                base["currencyLabel"] = "₽"
                base["refundedAt"] = fmt(FIXED_INSTANT)
                base["maskedPayment"] = "Visa **** 1234"
                base["serviceName"] = "Маникюр + покрытие"
                base["masterDisplayName"] = "Анна Тестова"
                base["fiscalReceiptUrl"] = "https://ofd.qleex.com/refund/preview"
            }
            "tip-receipt" -> {
                base["heading"] = "Спасибо за чаевые"
                base["intro"] = "Чек о чаевых отправлен мастеру."
                base["amount"] = "500,00"
                base["currencyLabel"] = "₽"
                base["paidAt"] = fmt(FIXED_INSTANT)
                base["maskedPayment"] = "Apple Pay"
                base["masterDisplayName"] = "Анна Тестова"
                base["fiscalReceiptUrl"] = "https://ofd.qleex.com/tip/preview"
            }
            // 2026-05-22 Phase C+ part 2: admin variants share fixture data
            // with client. Layout + i18n keys differ; payload is identical.
            "email-change-verify", "email-change-verify-admin", "email-change-verify-support" -> {
                base["heading"] = "Подтвердите смену email"
                base["intro"] = "Введите этот код в приложении, чтобы завершить смену email на этот адрес."
                base["code"] = "654321"
                base["ttlText"] = "Код действует 5 минут."
                base["didNotRequest"] = "Если вы не запрашивали смену — проигнорируйте это письмо."
            }
            "email-add-verify", "email-add-verify-admin", "email-add-verify-support" -> {
                base["heading"] = "Подтвердите email"
                base["intro"] = "Введите этот код в приложении, чтобы привязать email к аккаунту Qleex."
                base["code"] = "123456"
                base["ttlText"] = "Код действует 5 минут."
                base["didNotRequest"] = "Если вы не запрашивали привязку — проигнорируйте это письмо."
            }
            "email-change-alert", "email-change-alert-admin", "email-change-alert-support" -> {
                base["heading"] = "Изменён email на аккаунте"
                base["intro"] = "Кто-то изменил email на вашем аккаунте Qleex. Если это были вы — ничего делать не нужно."
                base["maskedNewEmail"] = "n***@example.com"
                base["revertExpiresAt"] = fmt(FIXED_INSTANT.plusSeconds(24 * 3600))
                base["ctaUrl"] = "https://qleex.com/email/revert?token=preview"
                base["ctaLabel"] = "Отменить смену"
                base["revertHelp"] = "Ссылка одноразовая и действует 24 часа. После этого срока email останется новым."
            }
            "email-changed-confirmed", "email-changed-confirmed-admin", "email-changed-confirmed-support" -> {
                base["heading"] = "Email на аккаунте обновлён"
                base["intro"] = "Готово — все следующие письма Qleex будут приходить на новый адрес. Если меняли email не вы, сразу напишите в поддержку."
                base["oldEmail"] = "old@example.com"
                base["newEmail"] = "new@example.com"
                base["changedAt"] = fmt(FIXED_INSTANT)
            }
            "email-reverted", "email-reverted-admin", "email-reverted-support" -> {
                base["heading"] = "Смена email отменена"
                base["intro"] = "Email на вашем аккаунте Qleex остался прежним — письма продолжат приходить на этот адрес. Если не вы отменяли смену, свяжитесь с поддержкой."
                base["restoredEmail"] = "old@example.com"
                base["revertedAt"] = fmt(FIXED_INSTANT)
            }
            "magic-link-login", "magic-link-login-master" -> {
                base["heading"] = "Войти в Qleex"
                base["intro"] = "Нажмите кнопку, чтобы войти. Никому не показывайте ссылку."
                base["loginUrl"] = "https://qleex.com/auth/magic?token=preview"
                base["ttlText"] = "Ссылка действует 10 минут."
                base["requesterContext"] = "Запрошено с устройства Safari · Москва"
                base["ctaLabel"] = "Войти"
            }
            // 2026-05-22 Phase C+: admin/support variants share fixture data
            // with client. Layout + i18n keys differ; payload is identical.
            "password-changed", "password-changed-admin", "password-changed-support" -> {
                base["heading"] = "Пароль изменён"
                base["intro"] = "Если это были вы — ничего делать не нужно."
                base["changedAt"] = fmt(FIXED_INSTANT)
                base["requesterContext"] = "Safari, Москва"
                base["ctaUrl"] = "https://qleex.com/auth/recover"
                base["ctaLabel"] = "Это был не я"
            }
            "new-device-login", "new-device-login-admin", "new-device-login-support", "new-device-login-master" -> {
                base["isUnfamiliarLocation"] = false
                base["deviceLabel"] = "iPhone · Safari"
                base["locationLabel"] = "Москва, Россия"
                base["signInAt"] = fmt(FIXED_INSTANT)
                base["ctaUrl"] = "https://qleex.com/auth/recover"
                base["ctaLabel"] = "Это был не я"
            }
            "account-locked", "account-locked-admin", "account-locked-support" -> {
                base["heading"] = "Аккаунт временно заблокирован"
                base["intro"] = "Из-за нескольких неудачных попыток входа аккаунт временно заблокирован для защиты."
                base["lockedUntil"] = fmt(FIXED_INSTANT.plusSeconds(15 * 60))
                base["ctaUrl"] = "https://qleex.com/auth/recover"
                base["ctaLabel"] = "Сбросить пароль"
            }
            "data-export-ready", "data-export-ready-admin" -> {
                base["heading"] = "Ваш архив готов"
                base["intro"] = "Мы собрали экспорт ваших персональных данных — он готов к загрузке. Архив будет доступен до указанной даты ниже. Если возникнут вопросы — мы рядом."
                base["downloadUrl"] = "https://qleex.com/legal/data-export/preview"
                base["expiresAt"] = fmt(FIXED_INSTANT.plusSeconds(7 * 86_400))
                base["fileSize"] = "12,4 МБ"
                base["ctaLabel"] = "Скачать архив"
            }
            "account-deletion-confirmed", "account-deletion-confirmed-admin" -> {
                base["heading"] = "Аккаунт удалён"
                base["intro"] = "Ваш аккаунт Qleex полностью удалён, персональные данные очищены."
                base["requestedAt"] = fmt(FIXED_INSTANT.minusSeconds(30 * 86_400))
                base["deletedAt"] = fmt(FIXED_INSTANT)
                base["recoveryWindowText"] = "Восстановление аккаунта больше невозможно. Если вы захотите вернуться — потребуется создать новый."
            }
            // Phase D: 5 unique support templates
            "ticket-assigned-support" -> {
                base["ticketId"] = "TKT-2456"
                base["ticketSubject"] = "Платёж не списался, но статус — оплачено"
                base["ticketCategory"] = if (locale.language == "en") "Payment issue" else "Платёж"
                base["ticketSeverity"] = if (locale.language == "en") "HIGH" else "Высокая"
                base["assignedBy"] = "Олег Тестов (L2 lead)"
                base["ctaUrl"] = "https://support.qleex.com/tickets/preview"
                base["ctaLabel"] = if (locale.language == "en") "Open ticket" else "Открыть тикет"
            }
            "ticket-new-urgent-support" -> {
                base["ticketId"] = "TKT-2457"
                base["ticketSubject"] = "Жалоба на безопасность в салоне"
                base["ticketCategory"] = if (locale.language == "en") "Safety" else "Безопасность"
                base["ticketSeverity"] = if (locale.language == "en") "HIGH" else "Высокая"
                base["customerName"] = "Анна Тестова"
                base["ctaUrl"] = "https://support.qleex.com/tickets/preview"
                base["ctaLabel"] = if (locale.language == "en") "Open urgent ticket" else "Открыть срочный тикет"
            }
            "ticket-customer-replied-support" -> {
                base["ticketId"] = "TKT-2456"
                base["ticketSubject"] = "Платёж не списался, но статус — оплачено"
                base["customerName"] = "Анна Тестова"
                base["ctaUrl"] = "https://support.qleex.com/tickets/preview"
                base["ctaLabel"] = if (locale.language == "en") "Read reply" else "Открыть ответ"
            }
            "refund-failed-support" -> {
                base["paymentId"] = "PAY-789012"
                base["customerName"] = "Иван Тестов"
                base["amount"] = "4 500 ₽"
                base["providerError"] = "T-Bank: insufficient_funds (provider charge-back limit reached)"
                base["ctaUrl"] = "https://admin.qleex.com/payments/preview"
                base["ctaLabel"] = if (locale.language == "en") "Open payment" else "Открыть платёж"
            }
            "ticket-queue-digest-support" -> {
                base["openCount"] = "47"
                base["urgentCount"] = "3"
                base["slaRiskCount"] = "5"
                base["unassignedCount"] = "12"
                base["ctaUrl"] = "https://support.qleex.com/tickets"
                base["ctaLabel"] = if (locale.language == "en") "Open queue" else "Открыть очередь"
            }
            // Phase C+ part 4: caller-integration sweep templates
            "campaign-review-approved-admin" -> {
                base["campaignTitle"] = "Майская акция · Подарок при первом заказе"
                base["approverName"] = "Олег Тестов"
                base["approvedAt"] = fmt(FIXED_INSTANT)
                base["reviewNotes"] = "Текст и сегмент согласованы. Запускайте по графику."
                base["ctaUrl"] = "https://admin.qleex.com/campaigns/preview"
                base["ctaLabel"] = if (locale.language == "en") "Open campaign" else "Открыть кампанию"
            }
            "campaign-review-rejected-admin" -> {
                base["campaignTitle"] = "Майская акция · Подарок при первом заказе"
                base["reviewerName"] = "Олег Тестов"
                base["reviewedAt"] = fmt(FIXED_INSTANT)
                base["reviewNotes"] = "Тема письма слишком похожа на маркетинговый спам — переформулируйте под транзакционный тон."
                base["ctaUrl"] = "https://admin.qleex.com/campaigns/preview"
                base["ctaLabel"] = if (locale.language == "en") "Edit campaign" else "Доработать"
            }
            "payout-settings-verified-master" -> {
                base["verifiedAt"] = fmt(FIXED_INSTANT)
                base["ctaUrl"] = "https://master.qleex.com/payouts"
                base["ctaLabel"] = if (locale.language == "en") "Open payouts" else "Открыть выплаты"
            }
            "payout-settings-rejected-master" -> {
                base["rejectedAt"] = fmt(FIXED_INSTANT)
                base["rejectReason"] = "ИНН и БИК не совпадают с банковским договором. Пожалуйста, отправьте обновлённые данные."
                base["ctaUrl"] = "https://master.qleex.com/payouts/settings"
                base["ctaLabel"] = if (locale.language == "en") "Update details" else "Обновить реквизиты"
            }
            "payout-batch-complete-admin" -> {
                base["hasFailures"] = false
                base["allSucceeded"] = true
                base["processedCount"] = "47"
                base["succeededCount"] = "47"
                base["failedCount"] = "0"
                base["totalAmount"] = "1 248 360 ₽"
                base["ctaUrl"] = "https://admin.qleex.com/payouts/batches/preview"
                base["ctaLabel"] = if (locale.language == "en") "Open batch" else "Открыть цикл"
            }
            // 2026-05-22 Phase C+ part 3: admin-unique workflow emails
            "audit-export-ready-admin" -> {
                base["dateRange"] = "01.05.2026 — 22.05.2026"
                base["rowCount"] = "14 832"
                base["fileSize"] = "8,3 МБ"
                base["expiresAt"] = fmt(FIXED_INSTANT.plusSeconds(7 * 86_400))
                base["downloadUrl"] = "https://admin.qleex.com/audit/exports/preview"
                base["ctaLabel"] = if (locale.language == "en") "Download audit" else "Скачать аудит"
            }
            "salon-export-ready-admin" -> {
                base["salonCount"] = "127"
                base["fileSize"] = "1,4 МБ"
                base["expiresAt"] = fmt(FIXED_INSTANT.plusSeconds(7 * 86_400))
                base["downloadUrl"] = "https://admin.qleex.com/salons/exports/preview"
                base["ctaLabel"] = if (locale.language == "en") "Download CSV" else "Скачать CSV"
            }
            "moderation-queue-pending-admin" -> {
                base["portfolioCount"] = "23"
                base["reviewCount"] = "8"
                base["masterCount"] = "2"
                base["ctaUrl"] = "https://admin.qleex.com/moderation"
                base["ctaLabel"] = if (locale.language == "en") "Open queue" else "Открыть очередь"
            }
            "security-incident-admin" -> {
                base["incidentType"] = if (locale.language == "en")
                    "Audit chain integrity degraded"
                else "Целостность audit chain ослаблена"
                base["severity"] = if (locale.language == "en") "HIGH" else "ВЫСОКАЯ"
                base["detectedAt"] = fmt(FIXED_INSTANT)
                base["ctaUrl"] = "https://admin.qleex.com/security/incidents/preview"
                base["ctaLabel"] = if (locale.language == "en") "Review incident" else "Посмотреть инцидент"
            }
            "admin-role-granted-admin" -> {
                base["grantedRole"] = if (locale.language == "en") "ADMIN" else "ADMIN"
                base["grantedBy"] = "Олег Тестов (super-admin)"
                base["grantedAt"] = fmt(FIXED_INSTANT)
                base["ctaUrl"] = "https://admin.qleex.com"
                base["ctaLabel"] = if (locale.language == "en") "Open admin panel" else "Открыть админ-панель"
            }
            "staff-invite-admin" -> {
                base["targetRole"] = "ADMIN"
                base["confirmUrl"] = "https://admin.qleex.com/auth/confirm-email#token=preview"
                base["tempPassword"] = "Temp-Preview-2026!"
                base["ctaLabel"] = if (locale.language == "en") "Confirm email" else "Подтвердить почту"
            }
            "staff-invite-support" -> {
                base["targetRole"] = "SUPPORT"
                base["confirmUrl"] = "https://support.qleex.com/auth/confirm-email#token=preview"
                base["tempPassword"] = "Temp-Preview-2026!"
                base["ctaLabel"] = if (locale.language == "en") "Confirm email" else "Подтвердить почту"
            }
            "aftercare-instructions" -> {
                base["heading"] = "Спасибо за визит — несколько советов по уходу"
                base["intro"] = "Мастер Анна Тестова оставила для вас рекомендации, чтобы результат радовал как можно дольше. Уделите минуту — этого вполне достаточно. Заботьтесь о себе!"
                base["serviceName"] = "Окрашивание волос"
                base["masterDisplayName"] = "Анна Тестова"
                base["instructionsHtml"] = "<p>Первые 48 часов:</p><ul><li>Не мыть голову</li><li>Избегать высоких температур (сауна, фен на максимуме)</li></ul><p>Дальше — мягкий шампунь без сульфатов, маска раз в неделю.</p>"
                base["instructionsPlain"] = "Первые 48 часов: не мыть голову, избегать высоких температур.\nДальше — мягкий шампунь без сульфатов, маска раз в неделю."
                base["ctaUrl"] = "https://qleex.com/bookings/preview"
                base["ctaLabel"] = "Открыть бронь"
            }
            "booking-no-show" -> {
                // heading + intro live in i18n. Preview shows manual variant.
                base["isAuto"] = false
                base["serviceName"] = "Стрижка"
                base["counterpartyLabel"] = if (role == "MASTER") "Клиент" else "Мастер"
                base["counterpartyDisplayName"] = if (role == "MASTER") "Иван Тестов" else "Анна Тестова"
                base["startsAt"] = fmt(FIXED_INSTANT)
                base["feeText"] = "Удержано: 30% от стоимости услуги"
                base["ctaUrl"] = "https://qleex.com/bookings/preview"
                base["ctaLabel"] = "Открыть бронь"
            }
            "gift-card-activated" -> {
                base["heading"] = "Вам подарили сертификат"
                base["intro"] = "Это приятно — кто-то выбрал именно вас для этого подарка. Сертификат уже активирован, его можно потратить на любую процедуру в Qleex. С наилучшими пожеланиями!"
                base["purchaserName"] = "Анна Тестова"
                base["serviceContextLine"] = "Доступно у любого мастера"
                base["amountDisplay"] = "5 000 ₽"
                base["code"] = "QLX-PREVIEW-DEMO"
                base["expiresAt"] = "31.12.2026"
                base["personalMessage"] = "С днём рождения! Балуй себя.<br>— Анна"
                base["personalMessagePlain"] = "С днём рождения! Балуй себя.\n— Анна"
                base["ctaUrl"] = "https://qleex.com/catalog"
                base["ctaLabel"] = "Выбрать мастера"
            }
            "waitlist-slot-available" -> {
                base["heading"] = "Слот, который вы ждали — свободен"
                base["intro"] = "Хорошие новости! Слот по вашему листу ожидания только что открылся. Откройте Qleex и забронируйте — первый, кто это сделает, заберёт его себе. Не упустите!"
                base["serviceName"] = "Окрашивание волос"
                base["masterDisplayName"] = "Анна Тестова"
                base["desiredDate"] = "30.05.2026"
                base["ctaUrl"] = "https://qleex.com/m/anna-testova/slots?date=2026-05-30"
                base["ctaLabel"] = "Забронировать"
            }
            "recurring-series-created" -> {
                base["heading"] = if (locale.language == "en") "Your recurring booking is set up" else "Серия броней подтверждена"
                base["intro"] = if (locale.language == "en") {
                    "All sessions of your recurring booking with Анна Тестова are on the schedule. The master will be ready at each chosen time. If anything changes — cancelling any session is one click away. Best of luck with the new rhythm!"
                } else {
                    "Все встречи серии у мастера Анна Тестова в расписании. Мастер будет ждать вас в каждое выбранное время. Если что-то изменится — отменить любую встречу можно в один клик. Удачи в новом ритме!"
                }
                base["serviceName"] = "Маникюр + покрытие"
                base["masterDisplayName"] = "Анна Тестова"
                base["intervalLabel"] = if (locale.language == "en") "Every 2 weeks" else "Каждые 2 недели"
                base["dayOfWeekLabel"] = if (locale.language == "en") "Monday" else "Понедельник"
                base["preferredTime"] = "14:00"
                base["ctaUrl"] = "https://qleex.com/profile/recurring?series=preview"
                base["ctaLabel"] = if (locale.language == "en") "Open series" else "Открыть серию"
            }
            "recurring-series-cancelled" -> {
                base["heading"] = if (locale.language == "en") "Recurring booking ended" else "Серия броней завершена"
                base["intro"] = if (locale.language == "en") {
                    "Your recurring booking series has ended and is no longer active. Whenever you'd like to come back or start a new series — we're always here. Have a great day!"
                } else {
                    "Серия повторяющихся броней завершена. Если решите вернуться или начать новую — мы всегда здесь. Хорошего дня!"
                }
                base["serviceName"] = "Маникюр + покрытие"
                base["masterDisplayName"] = "Анна Тестова"
                base["reasonText"] = if (locale.language == "en")
                    "The master ended the series."
                else "Мастер Анна Тестова завершила серию."
                base["ctaUrl"] = "https://qleex.com/profile/recurring?series=preview"
                base["ctaLabel"] = if (locale.language == "en") "Find another time" else "Найти другое время"
            }
            "booking-reassigned" -> {
                base["heading"] = if (locale.language == "en") "Your booking has a new master" else "У вашей брони новый мастер"
                base["intro"] = if (locale.language == "en") {
                    "Beauty Studio swapped the master on your booking. Your time and service stay the same. The new master is already in the loop and will be ready to meet you. Have a great day — see you soon!"
                } else {
                    "Салон Beauty Studio поменял мастера на вашей брони — время и услуга остаются прежними. Новый мастер уже в курсе и готов к встрече. Хорошего дня — увидимся скоро!"
                }
                base["serviceName"] = "Окрашивание волос"
                base["masterDisplayName"] = "Beauty Studio"
                base["startsAtDisplay"] = fmt(FIXED_INSTANT.plusSeconds(86_400))
                base["transitionLine"] = "Марина Тестова → Ольга Тестова"
                base["ctaUrl"] = "https://qleex.com/bookings?open=preview"
                base["ctaLabel"] = if (locale.language == "en") "Open booking" else "Открыть бронь"
            }
            "abandoned-booking-recovery" -> {
                // heading + intro live in i18n. {0}=serviceName, {1}=masterDisplayName.
                base["serviceName"] = "Маникюр + покрытие"
                base["masterDisplayName"] = "Анна Тестова"
                base["desiredStartDisplay"] = fmt(FIXED_INSTANT.plusSeconds(2 * 3600))
                base["ctaUrl"] = "https://qleex.com/masters/anna-testova?date=2026-05-15&service=preview&source=recovery"
                base["ctaLabel"] = if (locale.language == "en") "Finish booking" else "Завершить бронь"
            }
            "rebook-reminder" -> {
                // heading + intro live in i18n (arg-free). InfoCard Vars only.
                base["serviceName"] = "Маникюр + покрытие"
                base["masterDisplayName"] = "Анна Тестова"
                base["suggestedTimeDisplay"] = fmt(FIXED_INSTANT.plusSeconds(3 * 86_400))
                base["ctaUrl"] = "https://qleex.com/masters/anna-testova?source=rebook"
                base["ctaLabel"] = if (locale.language == "en") "Book again" else "Записаться снова"
            }
            "daily-summary" -> {
                // heading + intro live in i18n. {0}=masterName.
                // Booking-number format matches BookingNumberFormatter.format
                // (`Q-` + zero-padded 5-digit sequence). firstBookingHint is
                // concrete local time per 2026-05-22 builder change — emails
                // are checked infrequently so relative time goes stale.
                base["masterName"] = "Анна Тестова"
                base["bookingCountText"] = if (locale.language == "en") "Today: 3 bookings" else "Сегодня 3 записи"
                base["firstBookingHint"] = if (locale.language == "en") "First booking at 10:00" else "Первая запись в 10:00"
                base["bookings"] = listOf(
                    mapOf("time" to "10:00", "bookingNumber" to "Q-02031", "serviceName" to "Маникюр классический", "clientLine" to "Иван Тестов · нужен бесцветный лак"),
                    mapOf("time" to "12:30", "bookingNumber" to "Q-02032", "serviceName" to "Окрашивание корней", "clientLine" to "Мария Тестова"),
                    mapOf("time" to "16:00", "bookingNumber" to "Q-02033", "serviceName" to "Стрижка + укладка", "clientLine" to "Ольга Тестова · опаздываю на 5 минут"),
                )
                base["ctaUrl"] = "https://master.qleex.com/master/bookings?date=2026-05-15"
                base["ctaLabel"] = if (locale.language == "en") "Open today" else "Открыть сегодня"
            }
            "campaign-body" -> {
                // PR-§11.5 — admin marketing-stream campaign body. `subject` and
                // `bodyHtml` come from the campaign entity at send time; preview
                // shows a representative sanitised body that exercises the
                // operator-authored slot.
                base["subject"] = if (locale.language == "en") "Spring sale at Qleex" else "Весенняя акция в Qleex"
                base["previewText"] = if (locale.language == "en") "30% off all colouring this month." else "Скидка 30% на окрашивание весь месяц."
                base["bodyHtml"] = if (locale.language == "en") {
                    "<p>Hi! This March we are running <b>30% off</b> all colouring services.</p>" +
                        "<p>Book any master at <a href=\"https://qleex.com\">qleex.com</a> and the discount applies automatically.</p>"
                } else {
                    "<p>Привет! В марте — <b>скидка 30%</b> на все услуги окрашивания.</p>" +
                        "<p>Запишитесь к любому мастеру на <a href=\"https://qleex.com\">qleex.com</a>, скидка применится автоматически.</p>"
                }
                base["bodyPlain"] = if (locale.language == "en") {
                    "Hi! This March we are running 30% off all colouring services.\n\nBook any master at https://qleex.com — the discount applies automatically."
                } else {
                    "Привет! В марте — скидка 30% на все услуги окрашивания.\n\nЗапишитесь к любому мастеру на https://qleex.com — скидка применится автоматически."
                }
            }
            else -> error("Unknown template '$template' — add a fixture in EmailPreviewFixtures or update the template list.")
        }
        return base.toMap()
    }

    /**
     * PR-17 review-fix MED-2: declares which model var holds the URL of
     * the PRIMARY CTA button per template, vs secondary text-link URLs in
     * the body. Returns null for templates with no CTA at all (status-only
     * emails like otp-login or account-deletion-confirmed).
     *
     * Why this exists: `payment-receipt` has both `ctaUrl` (a secondary
     * text link to the booking page) and `fiscalReceiptUrl` (the actual
     * `<mj-button>` target). A naive `model["ctaUrl"] ?? ...` fallback
     * resolves to `ctaUrl` and the test ends up asserting on the wrong
     * URL — passing the test even if the fiscal-receipt button regressed.
     * The explicit map removes the ambiguity.
     */
    fun primaryCtaVar(template: String): String? = when (template) {
        // Pure code/status emails — no CTA button.
        "otp-login", "otp-login-admin", "otp-login-support", "otp-login-master",
        "email-add-verify-support", "email-change-verify-support",
        "email-changed-confirmed-support", "email-reverted-support",
        "account-locked-support",
        "account-deletion-confirmed", "account-deletion-confirmed-admin",
        "email-add-verify", "email-change-verify",
        "email-changed-confirmed", "email-reverted",
        // Phase C+ part 2 admin variants (also no-CTA except change-alert)
        "email-add-verify-admin", "email-change-verify-admin",
        "email-changed-confirmed-admin", "email-reverted-admin",
        // PR-§11.5 — campaign body has its CTA (if any) inside the
        // operator-authored bodyHtml as an inline <a href>; there is no
        // dedicated mj-button slot to validate.
        "campaign-body",
        -> null
        // Fiscal-receipt button is the primary CTA on the receipt family.
        "payment-receipt", "refund-receipt", "tip-receipt" -> "fiscalReceiptUrl"
        // Async export ready → download URL. Includes the admin-unique
        // audit/salon exports added in Phase C+ part 3 (same CTA semantics —
        // the button is the download link, not a navigation link).
        "data-export-ready", "data-export-ready-admin",
        "audit-export-ready-admin", "salon-export-ready-admin",
        -> "downloadUrl"
        // Magic-link login → loginUrl.
        "magic-link-login", "magic-link-login-master" -> "loginUrl"
        // Staff invite → confirm-email link is the primary CTA.
        "staff-invite-admin", "staff-invite-support" -> "confirmUrl"
        // Default for the booking / lifecycle / retention family.
        else -> "ctaUrl"
    }

    val ALL_TEMPLATES: List<String> = listOf(
        "otp-login",
        "otp-login-admin", // 2026-05-22 Phase C
        "otp-login-support", // 2026-05-22 Phase C
        "otp-login-master", // 2026-06 master-branded
        "booking-created",
        "booking-confirmed",
        "booking-cancelled",
        "booking-cancelled-master", // 2026-05-22 master/client split (dark variant)
        "booking-completed",
        "booking-rescheduled",
        "booking-rescheduled-master", // 2026-05-22 master/client split (dark variant)
        "reminder-24h",
        "reminder-24h-master", // 2026-05-22 master/client split (dark variant)
        "review-created",
        "account-welcome",
        "account-welcome-admin",
        "account-welcome-master",
        // Compliance batch (2026-05-09):
        "payment-receipt",
        "refund-receipt",
        "tip-receipt",
        "email-change-verify",
        "email-change-verify-admin", // Phase C+ part 2
        // Email management batch (2026-05-13, PR-3 of email-system plan):
        "email-add-verify",
        "email-add-verify-admin", // Phase C+ part 2
        "email-change-alert",
        "email-change-alert-admin", // Phase C+ part 2
        "email-changed-confirmed",
        "email-changed-confirmed-admin", // Phase C+ part 2
        "email-reverted",
        "email-reverted-admin", // Phase C+ part 2
        "magic-link-login",
        "magic-link-login-master", // 2026-06 master-branded
        "password-changed",
        "password-changed-admin",
        "new-device-login",
        "new-device-login-master", // 2026-06 master-branded
        "new-device-login-admin",
        "data-export-ready",
        "data-export-ready-admin",
        "account-deletion-confirmed",
        "account-deletion-confirmed-admin",
        // 2026-05-22 Phase C+ part 3: admin-unique workflow emails
        "audit-export-ready-admin",
        "salon-export-ready-admin",
        "moderation-queue-pending-admin",
        "security-incident-admin",
        "admin-role-granted-admin",
        // 2026-06-04 Phase F: staff invite onboarding
        "staff-invite-admin",
        "staff-invite-support",
        // Phase C+ part 4
        "campaign-review-approved-admin",
        "campaign-review-rejected-admin",
        "payout-settings-verified-master",
        "payout-settings-rejected-master",
        "payout-batch-complete-admin",
        // Phase D: support parity — 8 lifecycle clones + 5 unique
        "password-changed-support",
        "account-locked-support",
        "new-device-login-support",
        "email-add-verify-support",
        "email-change-verify-support",
        "email-change-alert-support",
        "email-changed-confirmed-support",
        "email-reverted-support",
        "ticket-assigned-support",
        "ticket-new-urgent-support",
        "ticket-customer-replied-support",
        "refund-failed-support",
        "ticket-queue-digest-support",
        "aftercare-instructions",
        "booking-no-show",
        // Orphan-event templates wired in PR-12 of email-system plan §3:
        "gift-card-activated",
        "waitlist-slot-available",
        // Recurring series wired in PR-14 of email-system plan §3:
        "recurring-series-created",
        "recurring-series-cancelled",
        // Daily summary (master) wired in PR-15 of email-system plan §3:
        "daily-summary",
        // Abandoned booking recovery wired in PR-16 of email-system plan §3:
        "abandoned-booking-recovery",
        // Rebook-reminder (win-back) email leg — Batch 3 Инкр.6:
        "rebook-reminder",
        // Booking reassigned wired in PR-18 of email-system plan §3:
        "booking-reassigned",
        // Account-lockout email wired in PR-31 of email-system plan §9.4:
        "account-locked",
        "account-locked-admin",
        // Admin marketing campaign body wired in PR-§11.5 B3:
        "campaign-body",
    )
}
