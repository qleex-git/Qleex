package com.qleex.finance

import com.qleex.common.exception.NotFoundException
import com.qleex.finance.dto.UpsertExpenseDto
import com.qleex.finance.entity.ExpenseEntry
import com.qleex.finance.enums.ExpenseCategory
import com.qleex.finance.repository.ExpenseEntryRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

class ExpenseServiceTest {

    private val expenseRepository: ExpenseEntryRepository = mock()
    private val masterProfileRepository: MasterProfileRepository = mock()
    private val properties = FinanceProperties(enabled = true)
    private val inventoryOff = com.qleex.inventory.InventoryProperties(enabled = false)
    private val service = ExpenseService(expenseRepository, masterProfileRepository, properties, inventoryOff)

    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000c1")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-0000000000c2")
    private val expenseId = UUID.fromString("00000000-0000-0000-0000-0000000000c3")

    private val user: User = mock { on { id } doReturn userId }
    private val masterProfile: MasterProfile = mock { on { id } doReturn masterId }

    @BeforeEach
    fun setUp() {
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(masterProfile)
    }

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val now = Instant.parse("2026-06-23T10:00:00Z")

    @Test
    fun `createExpense persists, trims the note, and returns the dto`() {
        whenever(expenseRepository.save(any<ExpenseEntry>())).thenAnswer { (it.arguments[0] as ExpenseEntry).also { e -> setId(e, expenseId) } }

        val dto = service.createExpense(
            user,
            UpsertExpenseDto(category = ExpenseCategory.RENT, amountKopecks = 50_000, incurredAt = now, note = "  Кресло  "),
        )

        assertEquals(ExpenseCategory.RENT, dto.category)
        assertEquals(50_000, dto.amountKopecks)
        assertEquals("Кресло", dto.note)
    }

    @Test
    fun `updateExpense mutates the owned entry`() {
        val existing = ExpenseEntry(masterProfile, ExpenseCategory.RENT, 50_000, now).also { setId(it, expenseId) }
        whenever(expenseRepository.findByIdAndMasterId(expenseId, masterId)).thenReturn(existing)
        whenever(expenseRepository.save(any<ExpenseEntry>())).thenAnswer { it.arguments[0] }

        val dto = service.updateExpense(
            user, expenseId,
            UpsertExpenseDto(category = ExpenseCategory.MARKETING, amountKopecks = 30_000, incurredAt = now),
        )

        assertEquals(ExpenseCategory.MARKETING, dto.category)
        assertEquals(30_000, existing.amountKopecks)
    }

    @Test
    fun `updateExpense on a non-owned entry throws 404`() {
        whenever(expenseRepository.findByIdAndMasterId(expenseId, masterId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.updateExpense(user, expenseId, UpsertExpenseDto(ExpenseCategory.OTHER, 1_000, now))
        }
    }

    @Test
    fun `listExpenses throws 404 when the finance feature is disabled`() {
        val disabled = ExpenseService(expenseRepository, masterProfileRepository, FinanceProperties(enabled = false), inventoryOff)
        assertThrows(NotFoundException::class.java) {
            disabled.listExpenses(user, now, now.plusSeconds(86_400))
        }
    }

    @Test
    fun `MATERIALS expense is rejected when the warehouse is on (material cost is COGS)`() {
        val withInventory = ExpenseService(
            expenseRepository, masterProfileRepository, properties, com.qleex.inventory.InventoryProperties(enabled = true),
        )
        assertThrows(com.qleex.common.exception.BusinessRuleException::class.java) {
            withInventory.createExpense(user, UpsertExpenseDto(ExpenseCategory.MATERIALS, 50_000, now))
        }
        // a non-material category is still accepted with inventory on
        whenever(expenseRepository.save(any<ExpenseEntry>())).thenAnswer { (it.arguments[0] as ExpenseEntry).also { e -> setId(e, expenseId) } }
        val ok = withInventory.createExpense(user, UpsertExpenseDto(ExpenseCategory.RENT, 50_000, now))
        assertEquals(ExpenseCategory.RENT, ok.category)
    }
}
