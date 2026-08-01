package com.qleex.auth

/**
 * Sub-site context for staff OTP emails.
 *
 * The `/api/v1/auth/staff/email/request` endpoint is shared between
 * admin.qleex.com, support.qleex.com, and other staff sub-sites. At send
 * time we can't lookup the user's Role without leaking email existence,
 * but the browser's Origin header tells us WHICH staff sub-site the
 * request came from — that's enough to pick the matching email template.
 *
 * - `ADMIN`   → otp-login-admin    (admin.qleex.com auth-page theme)
 * - `SUPPORT` → otp-login-support  (support.qleex.com auth-page theme)
 *
 * Default fallback when Origin doesn't match either subdomain: `ADMIN`.
 * Admin treatment is utility-first and works visually for finance /
 * super_admin / unknown contexts too.
 */
enum class StaffAudience {
    ADMIN,
    SUPPORT,
    ;

    companion object {
        fun fromHost(host: String?): StaffAudience? {
            val h = host?.lowercase()?.trim()?.split(":")?.first() ?: return null
            return when {
                h.startsWith("support.") -> SUPPORT
                h.startsWith("admin.") -> ADMIN
                else -> null
            }
        }

        /**
         * Resolution chain: Host > Origin host > ADMIN (default).
         * Mirrors [AccountContext.resolve] pattern — trust the proxy-set
         * Host header first, fall back to browser Origin, default to ADMIN.
         */
        fun resolve(host: String?, origin: String?): StaffAudience {
            fromHost(host)?.let { return it }
            val originHost = origin?.let {
                runCatching { java.net.URI(it).host }.getOrNull()
            }
            fromHost(originHost)?.let { return it }
            return ADMIN
        }

        /**
         * Аудитория по РОЛИ получателя — для писем, которые инициирует сервер, а не
         * браузер: смена пароля, блокировка аккаунта, вход с нового устройства,
         * управление email, приглашение сотрудника.
         *
         * Зачем (аудит 2026-08-01): у этих событий давно есть брендовые варианты
         * шаблонов (`password-changed-admin`, `account-locked-support`, …), но НИ ОДИН
         * вызывающий не передавал аудиторию — `templateFor(base, null)` возвращает
         * базовый КЛИЕНТСКИЙ шаблон, и сотрудники получали письма в клиентском
         * оформлении. Origin здесь не поможет: события рождаются внутри сервера, где
         * заголовков запроса может не быть вовсе. Роль — надёжный источник.
         *
         * CLIENT и MASTER → null: у них базовый шаблон и есть верный (для мастера
         * отдельные `-master` варианты выбираются флагом `master`, а не аудиторией).
         * FINANCE и SUPER_ADMIN → ADMIN: они работают в админ-интерфейсе, и
         * утилитарное admin-оформление им подходит (та же логика, что в [resolve]).
         */
        fun fromRole(role: com.qleex.users.enums.Role?): StaffAudience? = when (role) {
            com.qleex.users.enums.Role.SUPPORT -> SUPPORT
            com.qleex.users.enums.Role.ADMIN,
            com.qleex.users.enums.Role.FINANCE,
            com.qleex.users.enums.Role.SUPER_ADMIN,
            -> ADMIN
            else -> null
        }
    }
}
