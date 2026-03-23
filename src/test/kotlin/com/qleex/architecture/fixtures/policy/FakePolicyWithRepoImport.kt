package com.qleex.architecture.fixtures.policy

import org.springframework.data.jpa.repository.JpaRepository

/**
 * Synthetic fixture for ArchUnit negative test.
 * A policy class that depends on Spring Data — this MUST be caught by the policy isolation rule.
 * Exists solely in test sources; not compiled into production code.
 */
@Suppress("unused")
class FakePolicyWithRepoImport {
    // Reference to JpaRepository to create a dependency edge that ArchUnit should detect
    private val repoType: Class<*> = JpaRepository::class.java
}
