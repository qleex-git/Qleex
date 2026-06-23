package com.qleex.waitlist

import com.qleex.common.response.ApiResponse
import com.qleex.masters.MasterProfileService
import com.qleex.users.entity.User
import com.qleex.waitlist.dto.ManualOfferResultDto
import com.qleex.waitlist.dto.MasterWaitlistEntryDto
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

/**
 * T2.1 — master-facing waitlist queue view. The client-facing join / leave / claim API lives in
 * [WaitlistController] (`/api/v1/app/waitlist`); this controller answers the master's question
 * "who is waiting on ME for this day?", so the master calendar can surface the queue (and, later,
 * offer an idle gap to the next in line). Scoped to the caller's own master profile.
 */
@RestController
@RequestMapping("/api/v1/app/masters/me/waitlist")
@PreAuthorize("hasRole('MASTER')")
class MasterWaitlistController(
    private val waitlistService: WaitlistService,
    private val masterProfileService: MasterProfileService,
) {
    /** This master's queue for one day (ACTIVE + OFFERED, FIFO position). 404 if not a master. */
    @GetMapping
    fun getQueueForDate(
        @AuthenticationPrincipal user: User,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate,
    ): ResponseEntity<ApiResponse<List<MasterWaitlistEntryDto>>> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val masterProfileId = requireNotNull(profile.id) { "persisted master profile lacks id" }
        return ResponseEntity.ok(ApiResponse.success(waitlistService.getMasterQueueForDate(masterProfileId, date)))
    }

    /**
     * T2.1 — master offers an idle gap on this day to the top eligible client in the queue (fair: the
     * engine ranks, the master can't cherry-pick). Returns the outcome (OFFERED + whom / NO_MATCH /
     * OFFER_PENDING / …) so the FE can give the master precise feedback.
     */
    @PostMapping("/offer")
    fun offerToQueue(
        @AuthenticationPrincipal user: User,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate,
    ): ResponseEntity<ApiResponse<ManualOfferResultDto>> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val masterProfileId = requireNotNull(profile.id) { "persisted master profile lacks id" }
        return ResponseEntity.ok(ApiResponse.success(waitlistService.triggerOfferForDate(masterProfileId, date)))
    }
}
