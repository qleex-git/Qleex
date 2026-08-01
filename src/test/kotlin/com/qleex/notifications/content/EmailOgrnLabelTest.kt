package com.qleex.notifications.content

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Подпись номера госрегистрации в письмах приходит переменной, а не зашита строкой.
 *
 * Инцидент (аудит 2026-07-31): в общем компоненте подвала `@qleex/email-components`
 * было жёстко вписано «ОГРН». После регистрации оператора как ИП все скомпилированные
 * шаблоны печатали бы 15-значный ОГРНИП под подписью «ОГРН» — это вводит получателя
 * в заблуждение об организационно-правовой форме отправителя (ЗоЗПП ст.9 различает
 * сведения о регистрации юридического лица и индивидуального предпринимателя).
 *
 * Тест сторожит скомпилированные шаблоны, а не исходники: подпись приезжает из
 * SHA-пиненного пакета, и откат пина вернул бы жёсткую строку молча.
 */
class EmailOgrnLabelTest {

    private val templatesDir = File("src/main/resources/templates/email")

    @Test
    fun `ни один шаблон не содержит жёстко вписанную подпись ОГРН`() {
        val offenders = templatesDir.walkTopDown()
            .filter { it.isFile && (it.extension == "html" || it.extension == "txt") }
            .filter { it.readText().contains("ОГРН") }
            .map { it.name }
            .toList()

        assertThat(offenders)
            .describedAs("подпись должна приходить переменной legalEntityOgrnLabel — см. LegalProperties.entityOgrnLabel")
            .isEmpty()
    }

    @Test
    fun `шаблоны подставляют готовую строку с номером, а не голый номер`() {
        val withFooter = templatesDir.walkTopDown()
            .filter { it.isFile && it.extension == "html" }
            .filter { it.readText().contains("legalEntityOgrn") }
            .toList()

        assertThat(withFooter)
            .describedAs("подвал с номером госрегистрации должен быть хотя бы в части шаблонов")
            .isNotEmpty()

        // Подпись и номер склеены на бэкенде в legalEntityOgrnLine: два соседних <Var>
        // порождали React-маркер гидратации, который отбивает Phase-1 GATE.
        val wrongVariable = withFooter
            .filterNot { it.readText().contains("legalEntityOgrnLine") }
            .map { it.name }

        assertThat(wrongVariable)
            .describedAs("шаблон печатает номер мимо legalEntityOgrnLine")
            .isEmpty()
    }

    @Test
    fun `готовая строка склеивает подпись с номером, пустой номер даёт пустую строку`() {
        assertThat(LegalProperties(entityOgrn = "326965800128815").entityOgrnLine)
            .isEqualTo("ОГРНИП 326965800128815")
        assertThat(LegalProperties(entityOgrn = "1167746641303").entityOgrnLine)
            .isEqualTo("ОГРН 1167746641303")
        assertThat(LegalProperties(entityOgrn = "").entityOgrnLine).isEmpty()
    }

    @Test
    fun `подпись вычисляется по длине номера — ОГРНИП у ИП, ОГРН у юрлица`() {
        assertThat(LegalProperties(entityOgrn = "326965800128815").entityOgrnLabel).isEqualTo("ОГРНИП")
        assertThat(LegalProperties(entityOgrn = "1167746641303").entityOgrnLabel).isEqualTo("ОГРН")
        assertThat(LegalProperties(entityOgrn = "  326965800128815  ").entityOgrnLabel).isEqualTo("ОГРНИП")
        assertThat(LegalProperties(entityOgrn = "").entityOgrnLabel).isEqualTo("ОГРН")
    }
}
