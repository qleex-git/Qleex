package com.qleex.masters

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.ReorderPortfolioDto
import com.qleex.masters.entity.MasterPortfolioPhoto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.enums.UserStatus
import java.util.Optional
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MasterPortfolioServiceTest {

    private val photoRepo: MasterPortfolioPhotoRepository = mock()
    private val masterProfileService: MasterProfileService = mock()
    private val profileRepo: MasterProfileRepository = mock()

    private val service = MasterPortfolioService(
        masterPortfolioPhotoRepository = photoRepo,
        masterServiceRepository = mock(),
        masterProfileRepository = profileRepo,
        outboxService = mock(),
        storageService = mock(),
        cdnPurgeClient = mock(),
        masterProfileService = masterProfileService,
        s3ImageMagicBytesValidator = mock(),
    )

    private val masterUser = testUser(role = Role.MASTER)
    private val profileId = UUID.fromString("00000000-0000-0000-0000-0000000000a0")
    private val p1 = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val p2 = UUID.fromString("00000000-0000-0000-0000-0000000000a2")
    private val p3 = UUID.fromString("00000000-0000-0000-0000-0000000000a3")

    private fun setId(entity: Any, id: UUID) {
        val f = entity.javaClass.getDeclaredField("id"); f.isAccessible = true; f.set(entity, id)
    }

    private fun profile(): MasterProfile {
        val pr = MasterProfile(user = masterUser, displayName = "M", city = "Moscow", timezone = "UTC")
        setId(pr, profileId)
        return pr
    }

    private fun photo(id: UUID, sort: Int, status: ModerationStatus = ModerationStatus.APPROVED): MasterPortfolioPhoto {
        val pr = profile()
        val ph = MasterPortfolioPhoto(master = pr, url = "https://cdn/$id.jpg", sortOrder = sort, moderationStatus = status)
        setId(ph, id)
        return ph
    }

    @Test
    fun `reorderPortfolio rewrites sortOrder by index and returns non-rejected in new order`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
        val photos = listOf(photo(p1, 0), photo(p2, 1), photo(p3, 2))
        whenever(photoRepo.findAllByMasterIdOrderBySortOrderAsc(profileId)).thenReturn(photos)
        whenever(photoRepo.saveAll(any<Iterable<MasterPortfolioPhoto>>()))
            .thenAnswer { it.getArgument<Iterable<MasterPortfolioPhoto>>(0).toList() }

        // New order: p3, p1, p2
        val result = service.reorderPortfolio(masterUser, ReorderPortfolioDto(listOf(p3, p1, p2)))

        assertEquals(listOf(p3, p1, p2), result.map { it.id })
        assertEquals(0, photos.first { it.id == p3 }.sortOrder)
        assertEquals(1, photos.first { it.id == p1 }.sortOrder)
        assertEquals(2, photos.first { it.id == p2 }.sortOrder)
    }

    @Test
    fun `reorderPortfolio rejects duplicate ids`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
        whenever(photoRepo.findAllByMasterIdOrderBySortOrderAsc(profileId)).thenReturn(listOf(photo(p1, 0)))

        assertThrows(BusinessRuleException::class.java) {
            service.reorderPortfolio(masterUser, ReorderPortfolioDto(listOf(p1, p1)))
        }
    }

    @Test
    fun `reorderPortfolio rejects a partial list (would collide sortOrder)`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
        whenever(photoRepo.findAllByMasterIdOrderBySortOrderAsc(profileId))
            .thenReturn(listOf(photo(p1, 0), photo(p2, 1), photo(p3, 2)))

        assertThrows(BusinessRuleException::class.java) {
            service.reorderPortfolio(masterUser, ReorderPortfolioDto(listOf(p3, p1)))  // p2 omitted
        }
    }

    @Test
    fun `reorderPortfolio rejects an unknown photo id`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
        whenever(photoRepo.findAllByMasterIdOrderBySortOrderAsc(profileId)).thenReturn(listOf(photo(p1, 0)))

        assertThrows(NotFoundException::class.java) {
            service.reorderPortfolio(masterUser, ReorderPortfolioDto(listOf(p2)))
        }
    }

    @Test
    fun `getPortfolioForMaster returns non-rejected photos for a publicly-visible master`() {
        whenever(profileRepo.findById(profileId)).thenReturn(Optional.of(profile()))
        whenever(photoRepo.findAllByMasterIdOrderBySortOrderAsc(profileId))
            .thenReturn(listOf(photo(p1, 0), photo(p2, 1, ModerationStatus.REJECTED)))

        val result = service.getPortfolioForMaster(profileId, null)

        assertEquals(listOf(p1), result.map { it.id })
    }

    @Test
    fun `getPortfolioForMaster 404s for an inactive master`() {
        val inactive = profile().apply { isActive = false }
        whenever(profileRepo.findById(profileId)).thenReturn(Optional.of(inactive))

        assertThrows(NotFoundException::class.java) {
            service.getPortfolioForMaster(profileId, null)
        }
    }

    @Test
    fun `getPortfolioForMaster 404s when the master's user is not ACTIVE`() {
        val suspendedUser = testUser(role = Role.MASTER, status = UserStatus.SUSPENDED)
        val pr = MasterProfile(user = suspendedUser, displayName = "M", city = "Moscow", timezone = "UTC")
        setId(pr, profileId)
        whenever(profileRepo.findById(profileId)).thenReturn(Optional.of(pr))

        assertThrows(NotFoundException::class.java) {
            service.getPortfolioForMaster(profileId, null)
        }
    }

    @Test
    fun `getPortfolioForMaster 404s a tax-undeclared master when requireTaxDeclaration is on`() {
        // Same wiring as `service` but with the tax gate enabled — exercises the
        // requireTaxDeclaration && taxStatus == NOT_SET branch (off by default, so
        // untested via the shared `service`). profile() has taxStatus = NOT_SET.
        val taxGated = MasterPortfolioService(
            masterPortfolioPhotoRepository = photoRepo,
            masterServiceRepository = mock(),
            masterProfileRepository = profileRepo,
            outboxService = mock(),
            storageService = mock(),
            cdnPurgeClient = mock(),
            masterProfileService = masterProfileService,
            s3ImageMagicBytesValidator = mock(),
            catalogProperties = MasterCatalogProperties(requireTaxDeclaration = true),
        )
        whenever(profileRepo.findById(profileId)).thenReturn(Optional.of(profile()))

        assertThrows(NotFoundException::class.java) {
            taxGated.getPortfolioForMaster(profileId, null)
        }
    }
}
