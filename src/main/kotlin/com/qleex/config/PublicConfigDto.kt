package com.qleex.config

/**
 * Public client bootstrap config (`GET /api/v1/public/config`).
 *
 * Every field is an explicit, whitelisted boolean/string — never a raw flag map —
 * so the unauthenticated payload cannot leak unreleased internal feature names.
 */
data class PublicConfigDto(
    val featureFlags: FeatureFlagsDto,
    val killSwitches: KillSwitchesDto,
    val minSupportedAppVersion: MinAppVersionDto,
    val legal: LegalIdentityDto,
)

/**
 * Раскрытие сведений об операторе сервиса — 149-ФЗ ст.10 ч.2 и ЗоЗПП ст.9.
 * Фронтенд рисует этим подвал на каждой странице и блок «Реквизиты оператора»
 * в оферте.
 *
 * Почему это здесь, а не в `/actuator/info` (аудит 2026-07-31): подвал читал
 * именно actuator, а nginx на проде отдаёт actuator-пути наружу 403
 * (`allow 127.0.0.1; deny all`). То есть реквизиты не появились бы на сайте, даже
 * если заполнить переменные окружения — проверено на живом проде. Публичные
 * сведения должны ехать публичным же эндпоинтом.
 *
 * [address] опционален осознанно: у ИП это адрес места жительства, публиковать
 * который небезопасно. Рынок в такой ситуации публикует адрес для корреспонденции
 * (так делает Профи.ру) либо ограничивается идентификаторами и e-mail. Клиент
 * обязан корректно отрисовать блок с пустым адресом.
 */
data class LegalIdentityDto(
    /** «ИП Иванов Кирилл Сергеевич» — ФИО обязательно для ИП (ЗоЗПП ст.9). */
    val entityName: String,
    val entityInn: String,
    /** Для ИП это ОГРНИП (15 цифр), для юрлица — ОГРН (13). Поле общее. */
    val entityOgrn: String,
    val entityAddress: String,
    /**
     * Наименование зарегистрировавшего органа — ЗоЗПП ст.9 п.1 абз.2 требует его
     * от ИП наравне со сведениями о госрегистрации.
     */
    val entityRegistrar: String,
    val supportEmail: String,
)

/**
 * Feature availability the client uses to decide which UI surfaces to render.
 * Sourced from the live flag beans / `*Properties` (single source of truth — same
 * values the rest of the backend gates on).
 */
data class FeatureFlagsDto(
    val paymentsEnabled: Boolean,
    val phoneAuthEnabled: Boolean,
    val telegramMiniAppEnabled: Boolean,
    val turnstileEnabled: Boolean,
    val phoneManagementEnabled: Boolean,
    val identityManagementEnabled: Boolean,
    val emailManagementEnabled: Boolean,
    val magicLinkEnabled: Boolean,
    /**
     * Реферальная программа. Независима от [paymentsEnabled]: механика может
     * работать раньше платёжного рельса, но выпущенная награда не тратится,
     * пока `paymentsEnabled=false` — интерфейс обязан сказать это прямо.
     */
    val referralEnabled: Boolean,
)

/**
 * Per-feature remote kill-switches — the fast incident lever. Sourced via
 * [com.qleex.featureflags.FeatureFlagService] (runtime-mutable under the Unleash
 * provider, ~10s; env provider needs redeploy). Safe defaults: money/auth-gating
 * features fail **closed** (`false`), reversible UI features fail **open** (`true`),
 * so a flag-provider outage degrades gracefully.
 */
data class KillSwitchesDto(
    val booking: Boolean,
    val chat: Boolean,
    val giftCards: Boolean,
    val payments: Boolean,
)

/** Minimum supported app version floors (semver). Client compares its own build. */
data class MinAppVersionDto(
    val soft: PlatformVersionsDto,
    val hard: PlatformVersionsDto,
)

data class PlatformVersionsDto(
    val ios: String,
    val android: String,
)
