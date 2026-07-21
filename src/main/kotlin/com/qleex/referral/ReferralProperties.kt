package com.qleex.referral

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * Реферальная программа. Default OFF — как и `app.deposit.risk`, флаг РЕШЕНИЯ
 * независим от флага СПИСАНИЯ: механика (граф приглашений, квалификация,
 * выпуск награды) может работать раньше, чем платёжный рельс.
 *
 * Пока `app.payments.enabled=false`, выпущенный `REFERRAL_REWARD` отвергается
 * в `PromoCodeService` (`paymentMode != FULL_CARD`) — это НЕ обходится и НЕ
 * ослабляется; интерфейс обязан честно сказать «активируется вместе с оплатой
 * картой» (см. `spendable` в DTO).
 *
 * Auto-registered via @ConfigurationPropertiesScan.
 */
@Validated
@ConfigurationProperties(prefix = "app.referral")
data class ReferralProperties(
    val enabled: Boolean = false,

    /**
     * Сколько часов после регистрации приглашённый может подтвердить код.
     * Это и есть проверка «приглашённый реально новый» — не нужно трогать
     * пять auth-флоу, чтобы протащить `referralCode` в каждый DTO.
     */
    @field:Min(1) val claimWindowHours: Long = 72,

    /** Скидка приглашённому (%), персональный `REFERRAL_FRIEND`. */
    @field:Min(1) @field:Max(100) val friendDiscountPercent: Int = 10,

    /** Награда рефереру (%), персональный `REFERRAL_REWARD`. */
    @field:Min(1) @field:Max(100) val rewardDiscountPercent: Int = 15,

    /**
     * Потолок награды в копейках (деньги — Long, никогда Int). `null` = без потолка.
     *
     * Дефолт НЕ null сознательно: процент без потолка — это открытый чек на дорогой
     * услуге. 1000 ₽ ограничивает худший случай, оставаясь заметной наградой.
     */
    val rewardCapKopecks: Long? = 100_000L,

    /**
     * Минимальная стоимость КВАЛИФИЦИРУЮЩЕЙ записи, копейки.
     *
     * Отдельно от [minOrderKopecks] (тот про трату кода, этот — про его заработок).
     * Без этого порога награду приносила любая завершённая запись любой цены, а при
     * офлайн-расчёте «завершено» ничего не стоит подделать: услуга за 1 ₽, отмеченная
     * выполненной, выпускала процентную скидку.
     */
    @field:Min(0) val minQualifyingOrderKopecks: Long = 50_000L,

    /** Срок жизни выпущенной награды. */
    @field:Min(1) val rewardValidDays: Long = 90,

    /** Минимальная сумма заказа для обоих кодов, копейки. */
    @field:Min(0) val minOrderKopecks: Long = 100_000L,

    /**
     * Анти-фрод на СТОРОНЕ ВЫПЛАТЫ. Атрибуция уже защищена (самоприглашение, один
     * приглашённый навсегда, окно claim, ноль завершённых записей), но без потолка
     * реферер может наплодить N одноразовых аккаунтов, провести каждым одну дешёвую
     * запись и собрать N наград. Два независимых предела:
     *  - пожизненный — граница масштаба злоупотребления;
     *  - скользящее окно — граница СКОРОСТИ; именно оно ловит всплеск фермы аккаунтов,
     *    оставляя честному пользователю возможность приглашать годами.
     * Превышение переводит реферал в терминальный REJECTED (а не роняет событие),
     * чтобы одна и та же запись не обрабатывалась заново бесконечно.
     */
    @field:Min(1) val maxRewardsPerReferrer: Int = 25,

    @field:Min(1) val maxRewardsPerWindow: Int = 5,

    @field:Min(1) val rewardWindowDays: Long = 30,
)
