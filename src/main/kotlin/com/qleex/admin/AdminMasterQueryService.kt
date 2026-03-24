package com.qleex.admin

import com.qleex.admin.dto.AdminPortfolioPhotoDto
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class AdminMasterQueryService(
    private val portfolioPhotoRepository: MasterPortfolioPhotoRepository,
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
}
