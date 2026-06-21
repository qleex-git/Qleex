package com.qleex.waitlist

import com.qleex.clientnotes.ClientCrmAssembler
import com.qleex.clientnotes.ClientCrmSlim
import com.qleex.clientnotes.enums.ClientSegment
import com.qleex.waitlist.entity.WaitlistEntry
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Batch 4 #12 Инкр.1 — ранжирование waitlist-кандидатов по лояльности (детерминированно, без AI).
 *
 * До этого освободившийся слот предлагался строго FIFO (`eligible.first()` по `createdAt`). Теперь
 * среди тех, у кого слот реально доступен (отбор по доступности делает [WaitlistMatchingService]),
 * приоритет — самому лояльному клиенту; FIFO (старейший `createdAt`) разрывает ничью. Лояльность
 * берётся из уже существующего CRM-слоя ([ClientCrmAssembler.assembleSlim]): сегмент + число визитов +
 * оценка мастера — те же сигналы, что и в карточке клиента. Эвристика детерминированная (блокировка
 * Claude в РФ не мешает).
 */
@Service
class WaitlistRankingService(
    private val crmAssembler: ClientCrmAssembler,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    /**
     * Сортирует [eligible] по убыванию loyalty-скора (FIFO как tiebreaker) и возвращает тот же набор —
     * первый элемент — кому предлагать. Эмитит `waitlist.offer_rank{segment}` для победителя, чтобы
     * видеть, что ранжирование реально отдаёт слоты лояльным (а не просто старейшим в очереди).
     * Для 0–1 кандидата — no-op (CRM не дёргается).
     */
    fun rank(masterProfileId: UUID, eligible: List<WaitlistEntry>): List<WaitlistEntry> {
        if (eligible.size <= 1) return eligible
        val now = Instant.now(clock)
        val ranked = eligible
            .map { entry ->
                val slim = crmAssembler.assembleSlim(masterProfileId, entry.client.id!!, null, now)
                Scored(entry, score(slim), slim.segment)
            }
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.entry.createdAt })
        meterRegistry.counter("waitlist.offer_rank", "segment", ranked.first().segment.name).increment()
        return ranked.map { it.entry }
    }

    /**
     * Детерминированный loyalty-скор. Сегмент — грубый ярус; визиты + оценка мастера — тонкая настройка.
     * LAPSED выше NEW (есть история записей), но ниже активного RETURNING.
     */
    private fun score(slim: ClientCrmSlim): Int {
        val segmentWeight = when (slim.segment) {
            ClientSegment.LOYAL -> 300
            ClientSegment.RETURNING -> 200
            ClientSegment.LAPSED -> 150
            ClientSegment.NEW -> 100
        }
        return segmentWeight + slim.totalVisits * 10 + (slim.internalRating ?: 0) * 20
    }

    private data class Scored(val entry: WaitlistEntry, val score: Int, val segment: ClientSegment)
}
