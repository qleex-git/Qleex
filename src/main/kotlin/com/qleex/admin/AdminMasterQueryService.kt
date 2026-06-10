package com.qleex.admin

import com.qleex.admin.dto.AdminMasterAddressDto
import com.qleex.admin.dto.AdminPortfolioPhotoDto
import com.qleex.masters.enums.AddressVerificationStatus
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import org.springframework.data.domain.PageRequest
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

    /** Address-verification queue — defaults to NEEDS_VERIFICATION at the controller. */
    @Transactional(readOnly = true)
    fun listAddressesForVerification(status: AddressVerificationStatus, page: Int, size: Int): List<AdminMasterAddressDto> {
        val pageable = PageRequest.of(page, size)
        return masterProfileRepository.findAllByAddressVerification(status, pageable)
            .content.map { AdminMasterAddressDto.from(it) }
    }
}
