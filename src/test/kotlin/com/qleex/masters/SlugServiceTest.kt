package com.qleex.masters

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterSlugHistoryRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.util.UUID
import kotlin.random.Random

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SlugServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var slugHistoryRepository: MasterSlugHistoryRepository

    private lateinit var service: SlugService

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val otherMasterId = UUID.fromString("00000000-0000-0000-0000-000000000011")

    private fun testProfile(id: UUID = masterId): MasterProfile {
        val profile = MasterProfile(
            user = testUser(role = Role.MASTER),
            displayName = "Test",
            city = "Moscow",
        )
        val field = MasterProfile::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(profile, id)
        return profile
    }

    @BeforeEach
    fun setUp() {
        service = SlugService(masterProfileRepository, slugHistoryRepository, Random(42))
    }

    @Test
    fun `generateSlug from Latin name`() {
        val slug = service.generateSlug("Anna Nails")
        assertEquals("anna-nails", slug)
    }

    @Test
    fun `generateSlug from Cyrillic name`() {
        val slug = service.generateSlug("Анна Ногти")
        assertEquals("anna-nogti", slug)
    }

    @Test
    fun `transliterate handles tricky letters`() {
        assertEquals("schyoy", service.transliterate("щёйь"))
        assertEquals("", service.transliterate("ъ"))
    }

    @Test
    fun `normalize collapses spaces and special chars`() {
        assertEquals("anna-nails", service.normalize("Anna  Nails!!!"))
    }

    @Test
    fun `normalize removes leading and trailing dashes`() {
        assertEquals("anna", service.normalize("--Anna--"))
    }

    @Test
    fun `normalize truncates without trailing dash`() {
        val long = "a".repeat(60)
        val result = service.normalize(long)
        assertTrue(result.length <= SlugService.MAX_BASE_LENGTH)
        assertFalse(result.endsWith("-"))
    }

    @Test
    fun `validate valid slug`() {
        val result = service.validate("anna-nails")
        assertNull(result.error)
        assertEquals("anna-nails", result.normalized)
    }

    @Test
    fun `validate too short`() {
        val result = service.validate("ab")
        assertNotNull(result.error)
        assertTrue(result.error!!.contains("at least"))
    }

    @Test
    fun `validate too long raw input`() {
        val result = service.validate("a".repeat(55))
        assertNotNull(result.error)
        assertTrue(result.error!!.contains("at most"))
    }

    @Test
    fun `validate reserved word case-insensitive`() {
        val result = service.validate("Admin")
        assertEquals("admin", result.normalized)
        assertNotNull(result.error)
        assertTrue(result.error!!.contains("reserved"))
    }

    @Test
    fun `validate taken but excludeMasterId matches`() {
        whenever(masterProfileRepository.findBySlug("anna")).thenReturn(testProfile(masterId))

        val result = service.validate("anna", excludeMasterId = masterId)
        assertNull(result.error)
    }

    @Test
    fun `isTaken own history slug is not taken`() {
        whenever(masterProfileRepository.findBySlug("old-slug")).thenReturn(null)
        whenever(slugHistoryRepository.existsBySlug("old-slug")).thenReturn(true)
        whenever(slugHistoryRepository.existsBySlugAndMasterId("old-slug", masterId)).thenReturn(true)

        assertFalse(service.isTaken("old-slug", excludeMasterId = masterId))
    }

    @Test
    fun `isTaken other's history slug is taken`() {
        whenever(masterProfileRepository.findBySlug("other-slug")).thenReturn(null)
        whenever(slugHistoryRepository.existsBySlug("other-slug")).thenReturn(true)
        whenever(slugHistoryRepository.existsBySlugAndMasterId("other-slug", masterId)).thenReturn(false)

        assertTrue(service.isTaken("other-slug", excludeMasterId = masterId))
    }

    @Test
    fun `ensureUnique appends suffix on collision`() {
        whenever(masterProfileRepository.findBySlug("anna")).thenReturn(testProfile())
        whenever(slugHistoryRepository.existsBySlug("anna")).thenReturn(false)

        val result = service.ensureUnique("anna")
        assertEquals("anna-1", result)
    }

    @Test
    fun `ensureUnique respects max length`() {
        val base = "a".repeat(SlugService.MAX_BASE_LENGTH)
        whenever(masterProfileRepository.findBySlug(base)).thenReturn(testProfile())
        whenever(slugHistoryRepository.existsBySlug(base)).thenReturn(false)

        val result = service.ensureUnique(base)
        assertTrue(result.length <= SlugService.MAX_BASE_LENGTH)
        assertTrue(result.endsWith("-1"))
    }

    @Test
    fun `generateSlug blank name`() {
        val slug = service.generateSlug("")
        assertTrue(slug.startsWith("master-"))
        assertEquals(13, slug.length) // "master-" + 6 chars
    }
}
