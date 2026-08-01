package com.qleex.notifications.transport

import com.qleex.auth.StaffAudience
import com.qleex.users.enums.Role
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Контракт: если у события ЕСТЬ брендовый вариант шаблона, отправляющий код обязан
 * уметь его выбрать.
 *
 * Инцидент (аудит 2026-08-01, заявлен владельцем: «в админку приходят коды с
 * клиентским шаблоном»). В репозитории лежало ~20 брендовых шаблонов
 * (`password-changed-admin`, `account-locked-support`, `email-add-verify-admin`, …):
 * они компилировались, проходили снапшот-тесты и рендерились в превью. Но
 * `templateFor(base, audience)` при `audience = null` возвращает БАЗОВЫЙ клиентский
 * шаблон, а аудиторию не передавал НИ ОДИН из 36 вызывающих. То есть сотрудники и
 * мастера получали письма в клиентском оформлении, а брендовые варианты не
 * отправлялись ни разу.
 *
 * Тест — скан исходников: он ловит и новый вызов без аудитории, и возврат старого
 * поведения при рефакторинге.
 */
class StaffTemplateAudienceContractTest {

    private val kotlinRoot = File("src/main/kotlin")
    private val templatesDir = File("src/main/resources/templates/email")

    /**
     * События, у которых есть -admin / -support вариант И которые отправляются через
     * `templateFor(base, audience)`. Для них аудитория обязана приезжать от вызывающего.
     */
    private fun audienceDrivenBases(): List<String> =
        kotlinRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file -> Regex("""templateFor\("([a-z0-9-]+)"""").findAll(file.readText()).map { it.groupValues[1] } }
            .distinct()
            .toList()

    @Test
    fun `у каждого audience-driven события есть ОБА варианта — и admin, и support`() {
        val bases = audienceDrivenBases()
        assertThat(bases).describedAs("скан не нашёл ни одного templateFor — проверь регулярку").isNotEmpty()

        // Требуем именно оба: fromRole() возвращает и ADMIN, и SUPPORT, поэтому
        // отсутствие любого из вариантов = падение рендера у части сотрудников.
        // «Хотя бы один» здесь недостаточно — это и была бы дыра в проверке.
        val incomplete = bases.mapNotNull { base ->
            val missing = listOf("admin", "support")
                .filterNot { File(templatesDir, "$base-$it.html").exists() }
            if (missing.isEmpty()) null else "$base → нет вариантов: ${missing.joinToString()}"
        }
        assertThat(incomplete)
            .describedAs("событие ходит по аудитории, но вариант отсутствует — рендер упадёт у этой роли")
            .isEmpty()
    }

    @Test
    fun `ни один вызов lifecycle-письма для сотрудников не теряет аудиторию`() {
        // Пути, которые заведомо адресованы сотрудникам: там аудитория обязана быть явной.
        val staffCallSites = listOf(
            "auth/StaffAuthService.kt",
            "auth/mfa/StaffMfaService.kt",
            "auth/staff/StaffPasswordService.kt",
            "notifications/email/NewDeviceLoginNotifier.kt",
            "notifications/email/EmailManagementService.kt",
            "notifications/email/EmailManagementController.kt",
        )

        val offenders = mutableListOf<String>()
        staffCallSites.forEach { relative ->
            val file = File(kotlinRoot, "com/qleex/$relative")
            if (!file.exists()) {
                offenders += "$relative — файл не найден (переименован? обнови список)"
                return@forEach
            }
            val text = file.readText()
            // каждый вызов lifecycleEmailService.sendX(...) внутри этих файлов
            Regex("""lifecycleEmailService\.(send\w+)\(""").findAll(text).forEach { match ->
                val body = callBody(text, match.range.last + 1)
                if (!body.contains("audience")) {
                    offenders += "$relative: ${match.groupValues[1]} без audience"
                }
            }
        }

        assertThat(offenders)
            .describedAs("вызов уйдёт с клиентским шаблоном — передай audience = StaffAudience.fromRole(...)")
            .isEmpty()
    }

    /** Тело вызова от открывающей скобки до парной закрывающей. */
    private fun callBody(text: String, openParenIndex: Int): String {
        var depth = 1
        var i = openParenIndex
        while (depth > 0 && i < text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> depth--
            }
            i++
        }
        return text.substring(openParenIndex, i)
    }

    @Test
    fun `роль отображается в аудиторию — сотрудники да, клиент и мастер нет`() {
        assertThat(StaffAudience.fromRole(Role.SUPPORT)).isEqualTo(StaffAudience.SUPPORT)
        assertThat(StaffAudience.fromRole(Role.ADMIN)).isEqualTo(StaffAudience.ADMIN)
        assertThat(StaffAudience.fromRole(Role.FINANCE)).isEqualTo(StaffAudience.ADMIN)
        assertThat(StaffAudience.fromRole(Role.SUPER_ADMIN)).isEqualTo(StaffAudience.ADMIN)
        // Клиент и мастер получают базовый шаблон; мастеру отдельные варианты
        // выбираются флагом master, а не аудиторией.
        assertThat(StaffAudience.fromRole(Role.CLIENT)).isNull()
        assertThat(StaffAudience.fromRole(Role.MASTER)).isNull()
        assertThat(StaffAudience.fromRole(null)).isNull()
    }
}
