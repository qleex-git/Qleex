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
            "otp-login" -> {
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
                base["heading"] = "Новая запись"
                base["intro"] = "У вас новая запись от клиента."
                base["serviceName"] = "Маникюр классический"
                base["clientDisplayName"] = "Иван Тестов"
                base["startsAt"] = fmt(FIXED_INSTANT)
                base["ctaUrl"] = "https://qleex.com/master/bookings/preview"
                base["ctaLabel"] = "Подтвердить"
            }
            "booking-cancelled" -> {
                base["heading"] = "Запись отменена"
                base["intro"] = "К сожалению, запись была отменена."
                base["serviceName"] = "Окрашивание волос"
                base["startsAt"] = fmt(FIXED_INSTANT)
                base["cancelledByText"] = "Отменено клиентом"
                base["ctaUrl"] = "https://qleex.com/bookings"
                base["ctaLabel"] = "Найти другое время"
            }
            "booking-completed" -> {
                base["heading"] = "Спасибо за визит!"
                base["intro"] = "Поделитесь впечатлениями — мастеру важна обратная связь."
                base["serviceName"] = "Массаж лица"
                base["masterDisplayName"] = "Ольга Тестова"
                base["ctaUrl"] = "https://qleex.com/bookings/preview/review"
                base["ctaLabel"] = "Оставить отзыв"
            }
            "booking-rescheduled" -> {
                base["heading"] = "Запись перенесена"
                base["intro"] = "Время вашей записи изменилось."
                base["serviceName"] = "Депиляция"
                base["oldStartsAt"] = fmt(OLD_INSTANT)
                base["newStartsAt"] = fmt(NEW_INSTANT)
                base["ctaUrl"] = "https://qleex.com/bookings/preview"
                base["ctaLabel"] = "Открыть запись"
            }
            "reminder-24h" -> {
                base["heading"] = "Напоминание: запись завтра"
                base["intro"] = "Не забудьте про запись."
                base["serviceName"] = "Бровист — окрашивание + коррекция"
                base["counterpartyLabel"] = if (role == "MASTER") "Клиент" else "Мастер"
                base["counterpartyDisplayName"] = if (role == "MASTER") "Иван Тестов" else "Анна Тестова"
                base["startsAt"] = fmt(FIXED_INSTANT)
                base["ctaUrl"] = "https://qleex.com/bookings/preview"
                base["ctaLabel"] = "Открыть запись"
            }
            "reminder-1h" -> {
                base["heading"] = "Через час"
                base["intro"] = "Записан(а) на ближайший час."
                base["serviceName"] = "Стрижка"
                base["counterpartyLabel"] = if (role == "MASTER") "Клиент" else "Мастер"
                base["counterpartyDisplayName"] = if (role == "MASTER") "Иван Тестов" else "Тестовый Мастер"
                base["ctaUrl"] = "https://qleex.com/bookings/preview"
                base["ctaLabel"] = "Открыть запись"
            }
            "review-created" -> {
                base["heading"] = "Новый отзыв"
                base["intro"] = "Клиент оставил отзыв о вашей работе."
                base["clientDisplayName"] = "Иван Тестов"
                base["ratingStars"] = "★★★★★"
                base["reviewSnippet"] = "Очень довольна, всё прошло прекрасно. Рекомендую!"
                base["ctaUrl"] = "https://qleex.com/master/reviews/preview"
                base["ctaLabel"] = "Посмотреть отзыв"
            }
            "account-welcome" -> {
                base["heading"] = "Добро пожаловать в Qleex"
                base["intro"] = "Найдите своего мастера и запишитесь в один тап. Платформа объединяет проверенных специалистов индустрии красоты в одном приложении."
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
            "email-change-verify" -> {
                // Refactored 2026-05-13 from link-based to OTP-based per
                // docs/plans/email-system.md §1.2. Now matches LifecycleEmailService.sendEmailChangeOtp.
                base["heading"] = "Подтвердите смену email"
                base["intro"] = "Введите этот код в приложении, чтобы завершить смену email на этот адрес."
                base["code"] = "654321"
                base["ttlText"] = "Код действует 5 минут."
                base["didNotRequest"] = "Если вы не запрашивали смену — проигнорируйте это письмо."
            }
            "email-add-verify" -> {
                base["heading"] = "Подтвердите email"
                base["intro"] = "Введите этот код в приложении, чтобы привязать email к аккаунту Qleex."
                base["code"] = "123456"
                base["ttlText"] = "Код действует 5 минут."
                base["didNotRequest"] = "Если вы не запрашивали привязку — проигнорируйте это письмо."
            }
            "email-change-alert" -> {
                base["heading"] = "Изменён email на аккаунте"
                base["intro"] = "Кто-то изменил email на вашем аккаунте Qleex. Если это были вы — ничего делать не нужно."
                base["maskedNewEmail"] = "n***@example.com"
                base["revertExpiresAt"] = fmt(FIXED_INSTANT.plusSeconds(24 * 3600))
                base["ctaUrl"] = "https://qleex.com/email/revert?token=preview"
                base["ctaLabel"] = "Отменить смену"
                base["revertHelp"] = "Ссылка одноразовая и действует 24 часа. После этого срока email останется новым."
            }
            "email-changed-confirmed" -> {
                base["heading"] = "Email на аккаунте обновлён"
                base["intro"] = "Все следующие письма Qleex будут приходить на новый адрес."
                base["oldEmail"] = "old@example.com"
                base["newEmail"] = "new@example.com"
                base["changedAt"] = fmt(FIXED_INSTANT)
            }
            "email-reverted" -> {
                base["heading"] = "Смена email отменена"
                base["intro"] = "Email на вашем аккаунте Qleex остался прежним. Письма продолжат приходить на этот адрес."
                base["restoredEmail"] = "old@example.com"
                base["revertedAt"] = fmt(FIXED_INSTANT)
            }
            "magic-link-login" -> {
                base["heading"] = "Войти в Qleex"
                base["intro"] = "Нажмите кнопку, чтобы войти. Никому не показывайте ссылку."
                base["loginUrl"] = "https://qleex.com/auth/magic?token=preview"
                base["ttlText"] = "Ссылка действует 10 минут."
                base["requesterContext"] = "Запрошено с устройства Safari · Москва"
                base["ctaLabel"] = "Войти"
            }
            "password-changed" -> {
                base["heading"] = "Пароль изменён"
                base["intro"] = "Если это были вы — ничего делать не нужно."
                base["changedAt"] = fmt(FIXED_INSTANT)
                base["requesterContext"] = "Safari, Москва"
                base["ctaUrl"] = "https://qleex.com/auth/recover"
                base["ctaLabel"] = "Это был не я"
            }
            "new-device-login" -> {
                base["heading"] = "Новый вход в аккаунт"
                base["intro"] = "В ваш Qleex только что вошли с нового устройства."
                base["deviceLabel"] = "iPhone · Safari"
                base["locationLabel"] = "Москва, Россия"
                base["signInAt"] = fmt(FIXED_INSTANT)
                base["ctaUrl"] = "https://qleex.com/auth/recover"
                base["ctaLabel"] = "Это был не я"
            }
            "account-locked" -> {
                base["heading"] = "Аккаунт временно заблокирован"
                base["intro"] = "Из-за нескольких неудачных попыток входа аккаунт временно заблокирован для защиты."
                base["lockedUntil"] = fmt(FIXED_INSTANT.plusSeconds(15 * 60))
                base["ctaUrl"] = "https://qleex.com/auth/recover"
                base["ctaLabel"] = "Сбросить пароль"
            }
            "data-export-ready" -> {
                base["heading"] = "Архив готов к скачиванию"
                base["intro"] = "Ваш экспорт персональных данных собран и готов к загрузке."
                base["downloadUrl"] = "https://qleex.com/legal/data-export/preview"
                base["expiresAt"] = fmt(FIXED_INSTANT.plusSeconds(7 * 86_400))
                base["fileSize"] = "12,4 МБ"
                base["ctaLabel"] = "Скачать архив"
            }
            "account-deletion-confirmed" -> {
                base["heading"] = "Аккаунт удалён"
                base["intro"] = "Ваш аккаунт Qleex полностью удалён, персональные данные очищены."
                base["requestedAt"] = fmt(FIXED_INSTANT.minusSeconds(30 * 86_400))
                base["deletedAt"] = fmt(FIXED_INSTANT)
                base["recoveryWindowText"] = "Восстановление аккаунта больше невозможно. Если вы захотите вернуться — потребуется создать новый."
            }
            "aftercare-instructions" -> {
                base["heading"] = "Уход после процедуры"
                base["intro"] = "Анна Тестова прислала рекомендации по уходу — сохраните их."
                base["serviceName"] = "Окрашивание волос"
                base["masterDisplayName"] = "Анна Тестова"
                base["instructionsHtml"] = "<p>Первые 48 часов:</p><ul><li>Не мыть голову</li><li>Избегать высоких температур (сауна, фен на максимуме)</li></ul><p>Дальше — мягкий шампунь без сульфатов, маска раз в неделю.</p>"
                base["instructionsPlain"] = "Первые 48 часов: не мыть голову, избегать высоких температур.\nДальше — мягкий шампунь без сульфатов, маска раз в неделю."
                base["ctaUrl"] = "https://qleex.com/bookings/preview"
                base["ctaLabel"] = "Открыть запись"
            }
            "booking-no-show" -> {
                base["heading"] = "Запись отмечена как неявка"
                base["intro"] = "Запись зафиксирована как неявка."
                base["serviceName"] = "Стрижка"
                base["counterpartyLabel"] = if (role == "MASTER") "Клиент" else "Мастер"
                base["counterpartyDisplayName"] = if (role == "MASTER") "Иван Тестов" else "Анна Тестова"
                base["startsAt"] = fmt(FIXED_INSTANT)
                base["feeText"] = "Удержано: 30% от стоимости услуги"
                base["ctaUrl"] = "https://qleex.com/bookings/preview"
                base["ctaLabel"] = "Открыть запись"
            }
            "gift-card-activated" -> {
                base["heading"] = "Вам подарили сертификат"
                base["intro"] = "Сертификат активирован. Используйте код при бронировании любой процедуры на Qleex."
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
                base["heading"] = "Появился свободный слот"
                base["intro"] = "Слот по вашему листу ожидания открылся. Откройте Qleex и выберите время — слот достанется первому, кто запишется."
                base["serviceName"] = "Окрашивание волос"
                base["masterDisplayName"] = "Анна Тестова"
                base["desiredDate"] = "30.05.2026"
                base["ctaUrl"] = "https://qleex.com/m/anna-testova/slots?date=2026-05-30"
                base["ctaLabel"] = "Записаться"
            }
            "recurring-series-created" -> {
                base["heading"] = if (locale.language == "en") "Recurring booking is set up" else "Регулярная запись создана"
                base["intro"] = if (locale.language == "en")
                    "Your recurring booking series with Анна Тестова is confirmed."
                else "Серия повторяющихся записей у мастера Анна Тестова подтверждена."
                base["serviceName"] = "Маникюр + покрытие"
                base["masterDisplayName"] = "Анна Тестова"
                base["intervalLabel"] = if (locale.language == "en") "Every 2 weeks" else "Каждые 2 недели"
                base["dayOfWeekLabel"] = if (locale.language == "en") "Monday" else "Понедельник"
                base["preferredTime"] = "14:00"
                base["ctaUrl"] = "https://qleex.com/profile/recurring?series=preview"
                base["ctaLabel"] = if (locale.language == "en") "Open series" else "Открыть серию"
            }
            "recurring-series-cancelled" -> {
                base["heading"] = if (locale.language == "en") "Recurring booking cancelled" else "Регулярная запись отменена"
                base["intro"] = if (locale.language == "en")
                    "Your recurring booking series is no longer active."
                else "Серия повторяющихся записей больше не активна."
                base["serviceName"] = "Маникюр + покрытие"
                base["masterDisplayName"] = "Анна Тестова"
                base["reasonText"] = if (locale.language == "en")
                    "Анна Тестова cancelled the series."
                else "Мастер Анна Тестова отменил вашу регулярную запись."
                base["ctaUrl"] = "https://qleex.com/profile/recurring?series=preview"
                base["ctaLabel"] = if (locale.language == "en") "Find another time" else "Найти другое время"
            }
            "booking-reassigned" -> {
                base["heading"] = if (locale.language == "en") "Booking reassigned" else "Запись переназначена"
                base["intro"] = if (locale.language == "en")
                    "Beauty Studio swapped your stylist. Your time and service are unchanged."
                else "Салон Beauty Studio переназначил мастера на вашей записи. Время и услуга остались прежними."
                base["serviceName"] = "Окрашивание волос"
                base["masterDisplayName"] = "Beauty Studio"
                base["startsAtDisplay"] = fmt(FIXED_INSTANT.plusSeconds(86_400))
                base["transitionLine"] = "Марина Тестова → Ольга Тестова"
                base["ctaUrl"] = "https://qleex.com/bookings?open=preview"
                base["ctaLabel"] = if (locale.language == "en") "View booking" else "Посмотреть запись"
            }
            "abandoned-booking-recovery" -> {
                base["heading"] = if (locale.language == "en") "Your slot is still open" else "Слот ещё свободен"
                base["intro"] = if (locale.language == "en")
                    "You started booking Маникюр + покрытие with Анна Тестова but didn't finish. The slot is still available — finish to lock it in."
                else "Вы начали запись на «Маникюр + покрытие» к мастеру Анна Тестова, но не завершили её. Слот пока свободен — завершите запись, чтобы закрепить его."
                base["serviceName"] = "Маникюр + покрытие"
                base["masterDisplayName"] = "Анна Тестова"
                base["desiredStartDisplay"] = fmt(FIXED_INSTANT.plusSeconds(2 * 3600))
                base["ctaUrl"] = "https://qleex.com/masters/anna-testova?date=2026-05-15&service=preview&source=recovery"
                base["ctaLabel"] = if (locale.language == "en") "Finish booking" else "Завершить запись"
            }
            "daily-summary" -> {
                base["heading"] = if (locale.language == "en") "Good morning, Анна Тестова!" else "Доброе утро, Анна Тестова!"
                base["intro"] = if (locale.language == "en") "Here is your schedule for today." else "Вот расписание на сегодня."
                base["bookingCountText"] = if (locale.language == "en") "Today: 3 bookings" else "Сегодня 3 записи"
                base["firstBookingHint"] = if (locale.language == "en") "First booking in 1h 30min" else "Первая запись через 1ч 30мин"
                base["bookings"] = listOf(
                    mapOf("time" to "10:00", "bookingNumber" to "B-2031", "serviceName" to "Маникюр классический", "clientLine" to "Иван Тестов · нужен бесцветный лак"),
                    mapOf("time" to "12:30", "bookingNumber" to "B-2032", "serviceName" to "Окрашивание корней", "clientLine" to "Мария Тестова"),
                    mapOf("time" to "16:00", "bookingNumber" to "B-2033", "serviceName" to "Стрижка + укладка", "clientLine" to "Ольга Тестова · опаздываю на 5 минут"),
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
        "otp-login", "account-deletion-confirmed",
        "email-add-verify", "email-change-verify",
        "email-changed-confirmed", "email-reverted",
        // PR-§11.5 — campaign body has its CTA (if any) inside the
        // operator-authored bodyHtml as an inline <a href>; there is no
        // dedicated mj-button slot to validate.
        "campaign-body",
        -> null
        // Fiscal-receipt button is the primary CTA on the receipt family.
        "payment-receipt", "refund-receipt", "tip-receipt" -> "fiscalReceiptUrl"
        // Async export ready → download URL.
        "data-export-ready" -> "downloadUrl"
        // Magic-link login → loginUrl.
        "magic-link-login" -> "loginUrl"
        // Default for the booking / lifecycle / retention family.
        else -> "ctaUrl"
    }

    val ALL_TEMPLATES: List<String> = listOf(
        "otp-login",
        "booking-created",
        "booking-confirmed",
        "booking-cancelled",
        "booking-completed",
        "booking-rescheduled",
        "reminder-24h",
        "reminder-1h",
        "review-created",
        "account-welcome",
        // Compliance batch (2026-05-09):
        "payment-receipt",
        "refund-receipt",
        "tip-receipt",
        "email-change-verify",
        // Email management batch (2026-05-13, PR-3 of email-system plan):
        "email-add-verify",
        "email-change-alert",
        "email-changed-confirmed",
        "email-reverted",
        "magic-link-login",
        "password-changed",
        "new-device-login",
        "data-export-ready",
        "account-deletion-confirmed",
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
        // Booking reassigned wired in PR-18 of email-system plan §3:
        "booking-reassigned",
        // Account-lockout email wired in PR-31 of email-system plan §9.4:
        "account-locked",
        // Admin marketing campaign body wired in PR-§11.5 B3:
        "campaign-body",
    )
}
