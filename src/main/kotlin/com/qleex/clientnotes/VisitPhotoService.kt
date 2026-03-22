package com.qleex.clientnotes

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.CreateVisitPhotoDto
import com.qleex.clientnotes.dto.UploadUrlResponse
import com.qleex.clientnotes.dto.VisitPhotoDto
import com.qleex.clientnotes.entity.VisitPhoto
import com.qleex.clientnotes.enums.VisitPhotoStatus
import com.qleex.clientnotes.enums.VisitPhotoType
import com.qleex.clientnotes.repository.VisitPhotoRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.MasterProfileService
import com.qleex.storage.StorageService
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class VisitPhotoService(
    private val visitPhotoRepository: VisitPhotoRepository,
    private val bookingRepository: BookingRepository,
    private val masterProfileService: MasterProfileService,
    private val storageService: StorageService,
) {
    companion object {
        const val MAX_PHOTOS_PER_TYPE = 5
        val ALLOWED_CONTENT_TYPES = setOf("image/jpeg", "image/png", "image/webp")
    }

    @Transactional
    fun requestUpload(user: User, clientId: UUID, dto: CreateVisitPhotoDto): UploadUrlResponse {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val booking = bookingRepository.findById(dto.bookingId)
            .orElseThrow { NotFoundException("Booking not found") }

        if (booking.master.id != profile.id) throw NotFoundException("Booking not found")
        if (booking.client.id != clientId) throw BusinessRuleException("Client mismatch")
        if (booking.status !in listOf(BookingStatus.CONFIRMED, BookingStatus.CLIENT_ARRIVED, BookingStatus.COMPLETED))
            throw BusinessRuleException("Фото можно добавить только к подтверждённой или завершённой записи")

        if (dto.contentType !in ALLOWED_CONTENT_TYPES)
            throw BusinessRuleException("Допустимые форматы: JPEG, PNG, WebP")

        val count = visitPhotoRepository.countByBookingIdAndTypeAndStatusIn(
            dto.bookingId, dto.type, listOf(VisitPhotoStatus.PENDING, VisitPhotoStatus.READY)
        )
        if (count >= MAX_PHOTOS_PER_TYPE)
            throw BusinessRuleException("Максимум $MAX_PHOTOS_PER_TYPE фото типа ${dto.type}")

        val ext = when (dto.contentType) {
            "image/jpeg" -> "jpg"; "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg"
        }
        val key = "visit-photos/${profile.id}/$clientId/${dto.bookingId}/${dto.type.name.lowercase()}/${UUID.randomUUID()}.$ext"

        val photo = visitPhotoRepository.save(
            VisitPhoto(
                booking = booking, master = profile, client = booking.client,
                type = dto.type, storageKey = key,
            )
        )

        val uploadUrl = storageService.generatePresignedUploadUrl(key, dto.contentType, 10 * 1024 * 1024)
        return UploadUrlResponse(uploadUrl = uploadUrl, photoId = photo.id!!)
    }

    @Transactional
    fun confirmUpload(user: User, clientId: UUID, photoId: UUID): VisitPhotoDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val photo = visitPhotoRepository.findByIdAndMasterId(photoId, profile.id!!)
            ?: throw NotFoundException("Photo not found")
        if (photo.status != VisitPhotoStatus.PENDING)
            throw BusinessRuleException("Photo already confirmed")

        if (!storageService.verifyObjectExists(photo.storageKey))
            throw BusinessRuleException("Upload not completed")

        photo.status = VisitPhotoStatus.READY
        photo.photoUrl = storageService.getPublicUrl(photo.storageKey)
        photo.sortOrder = visitPhotoRepository.countByBookingIdAndTypeAndStatusIn(
            photo.booking.id!!, photo.type, listOf(VisitPhotoStatus.READY)
        ).toInt()
        visitPhotoRepository.save(photo)
        return VisitPhotoDto.from(photo)
    }

    @Transactional
    fun delete(user: User, clientId: UUID, photoId: UUID) {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val photo = visitPhotoRepository.findByIdAndMasterId(photoId, profile.id!!)
            ?: throw NotFoundException("Photo not found")
        storageService.deleteObject(photo.storageKey)
        visitPhotoRepository.delete(photo)
    }

    fun listByClient(user: User, clientId: UUID, bookingId: UUID? = null): List<VisitPhotoDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        return if (bookingId != null) {
            visitPhotoRepository.findByBookingIdAndMasterIdAndStatus(bookingId, profile.id!!, VisitPhotoStatus.READY)
        } else {
            visitPhotoRepository.findByMasterIdAndClientIdAndStatusOrderByCreatedAtDesc(profile.id!!, clientId, VisitPhotoStatus.READY)
        }.map { VisitPhotoDto.from(it) }
    }
}
