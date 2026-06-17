package com.qleex.admin

import com.qleex.admin.dto.AdminMasterAddressDto
import com.qleex.admin.dto.AdminPortfolioPhotoDto
import com.qleex.masters.enums.AddressVerificationStatus
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class AdminMasterQueryService(
    private val portfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val masterProfileRepository: MasterProfileRepository,
) {

    @Transactional(readOnly = true)
    fun listPortfolio(status: ModerationStatus?, page: Int, size: Int): List<AdminPortfolioPhotoDto> {
        val pageable = PageRequest.of(page, size)
        val photosPage = if (status != null) {
            portfolioPhotoRepository.findAllWithMasterByModerationStatus(status, pageable)
        } else {
            portfolioPhotoRepository.findAllWithMaster(pageable)
        }
        return photosPage.content.map { AdminPortfolioPhotoDto.from(it) }
    }

    /** All photos for one master (any status), sort order — the in-profile gallery. */
    @Transactional(readOnly = true)
    fun listPortfolioForMaster(masterId: java.util.UUID): List<AdminPortfolioPhotoDto> =
        portfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)
            .map { AdminPortfolioPhotoDto.from(it) }

    /** Address-verification queue — defaults to NEEDS_VERIFICATION at the controller. */
    @Transactional(readOnly = true)
    fun listAddressesForVerification(status: AddressVerificationStatus, page: Int, size: Int): List<AdminMasterAddressDto> {
        // Deterministic, recency-first order (most-recently-flagged on top) so
        // pages don't shift between requests; rides the V8 partial index on
        // updated_at. Secondary by id for a total order on equal timestamps.
        val pageable = PageRequest.of(
            page, size,
            Sort.by(Sort.Direction.DESC, "updatedAt").and(Sort.by(Sort.Direction.ASC, "id")),
        )
        return masterProfileRepository.findAllByAddressVerification(status, pageable)
            .content.map { AdminMasterAddressDto.from(it) }
    }
}
