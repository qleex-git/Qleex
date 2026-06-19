package com.qleex.chat.quickreply

import com.qleex.common.exception.BusinessRuleException
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class QuickReplyServiceTest {

    @Mock lateinit var repository: MasterQuickReplyRepository

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val master = testUser(id = masterId, role = Role.MASTER, name = "Master")

    private fun service() = QuickReplyService(repository)

    @Test
    fun `list merges app defaults ahead of custom replies`() {
        val custom = MasterQuickReply(master = master, text = "Мой шаблон").also {
            val f = it.javaClass.getDeclaredField("id"); f.isAccessible = true; f.set(it, UUID.randomUUID())
        }
        whenever(repository.findAllByMasterIdOrderBySortOrderAscCreatedAtAsc(masterId)).thenReturn(listOf(custom))

        val list = service().list(masterId)

        assertEquals(QuickReplyService.DEFAULTS.size + 1, list.size)
        assertTrue(list.first().isDefault)
        assertEquals("Мой шаблон", list.last().text)
        assertFalse(list.last().isDefault)
    }

    @Test
    fun `create rejects beyond the per-master limit`() {
        whenever(repository.countByMasterId(masterId)).thenReturn(QuickReplyService.MAX_CUSTOM.toLong())
        assertThrows(BusinessRuleException::class.java) { service().create(master, "ещё один") }
    }

    @Test
    fun `create trims and persists a custom reply`() {
        whenever(repository.countByMasterId(masterId)).thenReturn(0L)
        whenever(repository.save(any<MasterQuickReply>())).thenAnswer {
            (it.arguments[0] as MasterQuickReply).also { r ->
                val f = r.javaClass.getDeclaredField("id"); f.isAccessible = true; f.set(r, UUID.randomUUID())
            }
        }
        val dto = service().create(master, "  Привет  ")
        assertEquals("Привет", dto.text)
        assertFalse(dto.isDefault)
    }
}
