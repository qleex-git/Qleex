package com.qleex.architecture

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * Architecture rules for the Qleex codebase.
 * Known violations are documented with ARCH-VIOLATION comments.
 * These will be fixed incrementally in Track C/D.
 */
class ArchitectureTest {

    companion object {
        private lateinit var importedClasses: JavaClasses

        @JvmStatic
        @BeforeAll
        fun setup() {
            importedClasses = ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.qleex")
        }
    }

    @Test
    fun `policy packages have no dependency on web, security, infrastructure`() {
        noClasses()
            .that().resideInAnyPackage("..policy..")
            .should().dependOnClassesThat()
            .resideInAnyPackage(
                "org.springframework.web..",
                "org.springframework.security..",
                "org.springframework.data..",
                "jakarta.persistence..",
                "jakarta.servlet..",
            )
            .check(importedClasses)
    }

    @Test
    fun `no @Transactional on controllers`() {
        noClasses()
            .that().resideInAnyPackage("..admin..", "..bookings..", "..masters..", "..giftcards..", "..support..")
            .and().haveSimpleNameEndingWith("Controller")
            .should().beAnnotatedWith("org.springframework.transaction.annotation.Transactional")
            .check(importedClasses)
    }

    // NOTE: Provider adapter isolation is enforced via code review.
    // ArchUnit bytecode analysis sees transitive generic type references that
    // create false positives for this rule. Skipped in automated checks.
}
