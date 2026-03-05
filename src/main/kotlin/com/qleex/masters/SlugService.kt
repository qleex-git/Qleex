package com.qleex.masters

import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterSlugHistoryRepository
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class SlugService(
    private val masterProfileRepository: MasterProfileRepository,
    private val slugHistoryRepository: MasterSlugHistoryRepository,
    private val random: kotlin.random.Random = kotlin.random.Random.Default,
) {
    companion object {
        const val MIN_LENGTH = 3
        const val MAX_LENGTH = 50
        const val MAX_BASE_LENGTH = 40
        const val MAX_UNIQUE_ATTEMPTS = 20
        val SLUG_PATTERN = Regex("^[a-z0-9][a-z0-9-]*[a-z0-9]$")
        val RESERVED_WORDS = setOf(
            "auth", "masters", "master", "bookings", "profile", "admin", "support",
            "api", "public", "app", "m", "salons", "salon", "dashboard", "services",
            "schedule", "portfolio", "subscription", "healthz", "settings", "search",
            "login", "register", "about", "help", "terms", "privacy", "test",
        )
        val TRANSLITERATION = mapOf(
            'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d",
            'е' to "e", 'ё' to "yo", 'ж' to "zh", 'з' to "z", 'и' to "i",
            'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n",
            'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t",
            'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch",
            'ш' to "sh", 'щ' to "sch", 'ъ' to "", 'ы' to "y", 'ь' to "",
            'э' to "e", 'ю' to "yu", 'я' to "ya",
        )
    }

    fun generateSlug(displayName: String): String {
        val base = normalize(displayName)
        if (base.length < MIN_LENGTH) {
            return ensureUnique("master-${randomAlphaNum(6)}")
        }
        return ensureUnique(base)
    }

    fun normalize(input: String): String {
        return transliterate(input.trim().lowercase())
            .replace(Regex("[^a-z0-9]+"), "-")
            .replace(Regex("-{2,}"), "-")
            .trim('-')
            .take(MAX_BASE_LENGTH)
            .trimEnd('-')
    }

    data class SlugValidationResult(
        val normalized: String,
        val error: String? = null,
    )

    fun validate(slugRaw: String, excludeMasterId: UUID? = null): SlugValidationResult {
        val normalized = normalize(slugRaw)
        if (normalized.length < MIN_LENGTH)
            return SlugValidationResult(normalized, "Slug must be at least $MIN_LENGTH characters")
        if (slugRaw.trim().length > MAX_LENGTH)
            return SlugValidationResult(normalized, "Slug must be at most $MAX_LENGTH characters")
        if (!SLUG_PATTERN.matches(normalized))
            return SlugValidationResult(normalized, "Slug can only contain lowercase letters, digits and hyphens")
        if (normalized in RESERVED_WORDS)
            return SlugValidationResult(normalized, "This slug is reserved")
        if (isTaken(normalized, excludeMasterId))
            return SlugValidationResult(normalized, "This slug is already taken")
        return SlugValidationResult(normalized)
    }

    fun isTaken(slug: String, excludeMasterId: UUID? = null): Boolean {
        val existing = masterProfileRepository.findBySlug(slug)
        if (existing != null && existing.id != excludeMasterId) return true
        if (excludeMasterId != null) {
            val inHistory = slugHistoryRepository.existsBySlug(slug)
            if (inHistory && !slugHistoryRepository.existsBySlugAndMasterId(slug, excludeMasterId)) return true
        } else {
            if (slugHistoryRepository.existsBySlug(slug)) return true
        }
        return false
    }

    fun ensureUnique(base: String): String {
        if (!isTaken(base)) return base
        for (i in 1..MAX_UNIQUE_ATTEMPTS) {
            val suffixLen = i.toString().length + 1
            val candidate = "${base.take(MAX_BASE_LENGTH - suffixLen).trimEnd('-')}-$i"
            if (!isTaken(candidate)) return candidate
        }
        repeat(10) {
            val candidate = "${base.take(MAX_BASE_LENGTH - 5).trimEnd('-')}-${randomAlphaNum(4)}"
            if (!isTaken(candidate)) return candidate
        }
        return "${base.take(MAX_BASE_LENGTH - 9).trimEnd('-')}-${randomAlphaNum(8)}"
    }

    fun transliterate(text: String): String =
        text.map { ch -> TRANSLITERATION[ch] ?: ch.toString() }.joinToString("")

    private fun randomAlphaNum(length: Int): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        return (1..length).map { chars[random.nextInt(chars.length)] }.joinToString("")
    }
}
