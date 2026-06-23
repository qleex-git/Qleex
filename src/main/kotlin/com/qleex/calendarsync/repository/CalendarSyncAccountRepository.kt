package com.qleex.calendarsync.repository

import com.qleex.calendarsync.entity.CalendarSyncAccount
import com.qleex.calendarsync.enums.CalendarProvider
import com.qleex.calendarsync.enums.SyncAccountStatus
import com.qleex.calendarsync.enums.SyncDirection
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface CalendarSyncAccountRepository : JpaRepository<CalendarSyncAccount, UUID> {

    /** A master's connected calendars (the connect UI lists these). */
    fun findAllByMasterId(masterId: UUID): List<CalendarSyncAccount>

    /** Enforces the one-per-(master,provider) rule at the app layer (DB also has a UNIQUE). */
    fun findByMasterIdAndProvider(masterId: UUID, provider: CalendarProvider): CalendarSyncAccount?

    /**
     * Accounts the periodic PULL job should poll: a pull-capable direction in any of [statuses]. The
     * scheduler passes ACTIVE + ERROR so a transient failure self-heals on the next run; DISABLED
     * (master-paused) is excluded. PUSH-only accounts are excluded by the direction filter.
     */
    fun findAllByStatusInAndDirectionIn(
        statuses: Collection<SyncAccountStatus>,
        directions: Collection<SyncDirection>,
    ): List<CalendarSyncAccount>
}
