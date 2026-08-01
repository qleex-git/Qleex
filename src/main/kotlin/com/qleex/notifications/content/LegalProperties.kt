package com.qleex.notifications.content

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * `app.legal.*` — identity disclosure values for the email footer (38-ФЗ ст.18 + 152-ФЗ).
 * Values come from env so the footer is correct the day the юрлицо registration completes.
 *
 * Blank values are intentional: `_partials/legal_footer.mjml` only renders the corresponding
 * line if the field is non-blank, so a pre-registration deploy ships a degraded footer
 * (entity name + support email) instead of a footer with `· ИНН  · ОГРН ·` placeholder text.
 */
@ConfigurationProperties(prefix = "app.legal")
data class LegalProperties(
    val entityName: String = "Qleex",
    val entityInn: String = "",
    val entityOgrn: String = "",
    val entityAddress: String = "",
    val supportEmail: String = "support@qleex.com",
    /**
     * E.164 phone number for the customer-support hotline. Blank by default
     * (pre-юрлицо, pre-call-center). Surfaces in the CTA payload of
     * [com.qleex.notifications.email.EmailVerificationGuard] so the frontend
     * can offer "позвонить в поддержку" alongside the add-email link, AND in
     * the email footer once we add the corresponding partial.
     */
    val supportPhone: String = "",

    /**
     * Наименование органа, зарегистрировавшего индивидуального предпринимателя
     * (например, «Межрайонная ИФНС России N NN по <субъекту РФ>»), и при желании
     * дата регистрации.
     *
     * Не украшение: ЗоЗПП ст.9 п.1 абз.2 требует от исполнителя-ИП довести до
     * потребителя «информацию о государственной регистрации И НАИМЕНОВАНИИ
     * ЗАРЕГИСТРИРОВАВШЕГО ЕГО ОРГАНА» — одного ОГРНИП по букве закона мало
     * (сверено с текстом закона 2026-07-31). Значение берётся из Листа записи
     * ЕГРИП по форме Р60009.
     *
     * Пустое значение допустимо: блок реквизитов деградирует, а не ломается.
     */
    val entityRegistrar: String = "",
) {
    /**
     * Подпись номера государственной регистрации: у индивидуального предпринимателя
     * это ОГРНИП (15 цифр), у юридического лица — ОГРН (13).
     *
     * Вычисляется здесь, а не зашита в шаблон: до 2026-07-31 подпись «ОГРН» была
     * жёстко вписана в общий компонент подвала писем, и после регистрации ИП все 78
     * шаблонов печатали бы 15-значный ОГРНИП под подписью «ОГРН». Тот же расчёт по
     * длине делает фронтенд (`ogrnLabel` в lib/api/legal.ts) — правило одно.
     */
    val entityOgrnLabel: String
        get() = if (entityOgrn.trim().length == 15) "ОГРНИП" else "ОГРН"

    /**
     * Готовая строка «ОГРНИП 3269…» / «ОГРН 1167…» для подвала письма.
     *
     * Склеивается ЗДЕСЬ, а не в шаблоне: два соседних `<Var>` в общем компоненте дают
     * React-маркер гидратации `<!-- -->`, который отбивает Phase-1 GATE (на таких
     * маркерах ломается рендерер Word). Пустой номер → пустая строка, и подвал прячет
     * блок целиком.
     */
    val entityOgrnLine: String
        get() = if (entityOgrn.isBlank()) "" else "$entityOgrnLabel ${entityOgrn.trim()}"
}
