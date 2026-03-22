package com.qleex.clientnotes

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.CreateVisitPhotoDto
import com.qleex.clientnotes.entity.VisitPhoto
import com.qleex.clientnotes.enums.VisitPhotoStatus
import com.qleex.clientnotes.enums.VisitPhotoType
import com.qleex.clientnotes.repository.VisitPhotoRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.MasterProfileService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.storage.StorageService
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant
import java.util.*

@ExtendWith(MockitoExtension::class)
class VisitPhotoServiceTest {

    @Mock lateinit var visitPhotoRepository: VisitPhotoRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var masterProfileService: MasterProfileService
    @Mock lateinit var storageService: StorageService

    private lateinit var service: VisitPhotoService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val photoId = UUID.fromString("00000000-0000-0000-0000-000000000030")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)
    private val clientUser = testUser(id = clientId, role = Role.CLIENT)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    private fun testBooking(
        master: MasterProfile,
        status: BookingStatus = BookingStatus.CONFIRMED,
    ): Booking {
        val svc = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(svc, serviceId)
        val booking = Booking(
            client = clientUser,
            master = master,
            service = svc,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = status,
        )
        setId(booking, bookingId)
        return booking
    }

    @BeforeEach
    fun setUp() {
        service = VisitPhotoService(visitPhotoRepository, bookingRepository, masterProfileService, storageService)
    }

    @Test
    fun `requestUpload success`() {
        val master = testMasterProfile()
        val booking = testBooking(master)
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(visitPhotoRepository.countByBookingIdAndTypeAndStatusIn(eq(bookingId), eq(VisitPhotoType.BEFORE), any())).thenReturn(0L)
        whenever(visitPhotoRepository.save(any<VisitPhoto>())).thenAnswer {
            val photo = it.arguments[0] as VisitPhoto
            setId(photo, photoId)
            photo
        }
        whenever(storageService.generatePresignedUploadUrl(any(), any(), any())).thenReturn("https://s3.example.com/upload")

        val result = service.requestUpload(
            masterUser, clientId,
            CreateVisitPhotoDto(bookingId = bookingId, type = VisitPhotoType.BEFORE, contentType = "image/jpeg"),
        )

        assertEquals(photoId, result.photoId)
        assertEquals("https://s3.example.com/upload", result.uploadUrl)
        verify(visitPhotoRepository).save(any<VisitPhoto>())
    }

    @Test
    fun `requestUpload maxPhotosReached`() {
        val master = testMasterProfile()
        val booking = testBooking(master)
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(visitPhotoRepository.countByBookingIdAndTypeAndStatusIn(eq(bookingId), eq(VisitPhotoType.BEFORE), any())).thenReturn(5L)

        assertThrows<BusinessRuleException> {
            service.requestUpload(
                masterUser, clientId,
                CreateVisitPhotoDto(bookingId = bookingId, type = VisitPhotoType.BEFORE, contentType = "image/jpeg"),
            )
        }
    }

    @Test
    fun `requestUpload wrongBooking`() {
        val master = testMasterProfile()
        val otherMaster = MasterProfile(user = testUser(id = UUID.randomUUID(), role = Role.MASTER), displayName = "Other", city = "SPB")
        setId(otherMaster, UUID.randomUUID())
        val booking = testBooking(otherMaster)
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows<NotFoundException> {
            service.requestUpload(
                masterUser, clientId,
                CreateVisitPhotoDto(bookingId = bookingId, type = VisitPhotoType.BEFORE, contentType = "image/jpeg"),
            )
        }
    }

    @Test
    fun `requestUpload cancelledBooking`() {
        val master = testMasterProfile()
        val booking = testBooking(master, status = BookingStatus.CANCELLED)
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows<BusinessRuleException> {
            service.requestUpload(
                masterUser, clientId,
                CreateVisitPhotoDto(bookingId = bookingId, type = VisitPhotoType.BEFORE, contentType = "image/jpeg"),
            )
        }
    }

    @Test
    fun `requestUpload invalidContentType`() {
        val master = testMasterProfile()
        val booking = testBooking(master)
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows<BusinessRuleException> {
            service.requestUpload(
                masterUser, clientId,
                CreateVisitPhotoDto(bookingId = bookingId, type = VisitPhotoType.BEFORE, contentType = "image/gif"),
            )
        }
    }

    @Test
    fun `confirmUpload success`() {
        val master = testMasterProfile()
        val booking = testBooking(master)
        val photo = VisitPhoto(
            booking = booking, master = master, client = clientUser,
            type = VisitPhotoType.BEFORE, storageKey = "visit-photos/key.jpg",
        )
        setId(photo, photoId)
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(visitPhotoRepository.findByIdAndMasterId(photoId, masterId)).thenReturn(photo)
        whenever(storageService.verifyObjectExists("visit-photos/key.jpg")).thenReturn(true)
        whenever(storageService.getPublicUrl("visit-photos/key.jpg")).thenReturn("https://cdn.example.com/key.jpg")
        whenever(visitPhotoRepository.countByBookingIdAndTypeAndStatusIn(eq(bookingId), eq(VisitPhotoType.BEFORE), any())).thenReturn(1L)
        whenever(visitPhotoRepository.save(any<VisitPhoto>())).thenAnswer { it.arguments[0] }

        val result = service.confirmUpload(masterUser, clientId, photoId)

        assertEquals(photoId, result.id)
        assertEquals(VisitPhotoStatus.READY, photo.status)
        assertEquals("https://cdn.example.com/key.jpg", result.photoUrl)
    }

    @Test
    fun `confirmUpload missingS3Object`() {
        val master = testMasterProfile()
        val booking = testBooking(master)
        val photo = VisitPhoto(
            booking = booking, master = master, client = clientUser,
            type = VisitPhotoType.BEFORE, storageKey = "visit-photos/missing.jpg",
        )
        setId(photo, photoId)
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(visitPhotoRepository.findByIdAndMasterId(photoId, masterId)).thenReturn(photo)
        whenever(storageService.verifyObjectExists("visit-photos/missing.jpg")).thenReturn(false)

        assertThrows<BusinessRuleException> {
            service.confirmUpload(masterUser, clientId, photoId)
        }
    }

    @Test
    fun `listReturnsReadyOnly`() {
        val master = testMasterProfile()
        val booking = testBooking(master)
        val readyPhoto = VisitPhoto(
            booking = booking, master = master, client = clientUser,
            type = VisitPhotoType.BEFORE, storageKey = "key1.jpg",
            status = VisitPhotoStatus.READY, photoUrl = "https://cdn.example.com/key1.jpg",
        )
        setId(readyPhoto, photoId)

        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(visitPhotoRepository.findByBookingIdAndMasterIdAndStatus(bookingId, masterId, VisitPhotoStatus.READY))
            .thenReturn(listOf(readyPhoto))

        val result = service.listByClient(masterUser, clientId, bookingId)

        assertEquals(1, result.size)
        assertEquals(photoId, result[0].id)
        assertEquals("https://cdn.example.com/key1.jpg", result[0].photoUrl)
        // Verify that only READY status is queried
        verify(visitPhotoRepository).findByBookingIdAndMasterIdAndStatus(bookingId, masterId, VisitPhotoStatus.READY)
    }
}
