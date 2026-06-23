package com.qleex.finance

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.finance.dto.ExpenseDto
import com.qleex.finance.dto.UpsertExpenseDto
import com.qleex.finance.entity.ExpenseEntry
import com.qleex.finance.enums.ExpenseCategory
import com.qleex.finance.repository.ExpenseEntryRepository
import com.qleex.inventory.InventoryProperties
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * #11 финмодуль — master-scoped expense entries (rent / расходники / обучение / реклама / налог / …).
 * Gated by [FinanceProperties.enabled] (404 when off). Hard-delete (a mis-entry is removable; not a ledger).
 */
@Service
class ExpenseService(
    private val expenseRepository: ExpenseEntryRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val properties: FinanceProperties,
    private val inventoryProperties: InventoryProperties,
) {

    @Transactional(readOnly = true)
    fun listExpenses(user: User, from: Instant, to: Instant): List<ExpenseDto> {
        requireValidPeriod(from, to)
        return expenseRepository.findByMasterAndPeriod(masterId(user), from, to).map { ExpenseDto.from(it) }
    }

    @Transactional
    fun createExpense(user: User, dto: UpsertExpenseDto): ExpenseDto {
        val master = masterProfile(user)
        rejectMaterialsWhenInventoryTracked(dto.category)
        val saved = expenseRepository.save(
            ExpenseEntry(
                master = master,
                category = dto.category,
                amountKopecks = dto.amountKopecks,
                incurredAt = dto.incurredAt,
                note = dto.note?.trim(),
            ),
        )
        return ExpenseDto.from(saved)
    }

    @Transactional
    fun updateExpense(user: User, id: UUID, dto: UpsertExpenseDto): ExpenseDto {
        val e = ownedExpense(id, masterId(user))
        rejectMaterialsWhenInventoryTracked(dto.category)
        e.category = dto.category
        e.amountKopecks = dto.amountKopecks
        e.incurredAt = dto.incurredAt
        e.note = dto.note?.trim()
        return ExpenseDto.from(expenseRepository.save(e))
    }

    @Transactional
    fun deleteExpense(user: User, id: UUID) {
        expenseRepository.delete(ownedExpense(id, masterId(user)))
    }

    /**
     * Material cost has exactly ONE home in the P&L. With the warehouse on, it is recognised as COGS
     * (BOM consumption); a `MATERIALS` expense entry would then be subtracted a second time. Reject it
     * so the two paths are mutually exclusive — when inventory is OFF the category stays available as
     * the only way to capture material spend.
     */
    private fun rejectMaterialsWhenInventoryTracked(category: ExpenseCategory) {
        if (category == ExpenseCategory.MATERIALS && inventoryProperties.enabled) {
            throw BusinessRuleException(
                "Расходники учитываются через склад (себестоимость списывается автоматически). " +
                    "Не заносите их отдельной статьёй «Материалы», иначе они вычтутся дважды.",
            )
        }
    }

    private fun masterProfile(user: User): MasterProfile {
        if (!properties.enabled) throw notFound()
        return masterProfileRepository.findByUserId(requireNotNull(user.id)) ?: throw notFound()
    }

    private fun masterId(user: User): UUID = masterProfile(user).id!!

    private fun ownedExpense(id: UUID, masterId: UUID): ExpenseEntry =
        expenseRepository.findByIdAndMasterId(id, masterId) ?: throw notFound()

    private fun notFound() = NotFoundException("Расход не найден")
}
