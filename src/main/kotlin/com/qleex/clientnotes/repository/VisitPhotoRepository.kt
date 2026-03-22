package com.qleex.clientnotes.repository

import com.qleex.clientnotes.entity.VisitPhoto
import com.qleex.clientnotes.enums.VisitPhotoStatus
import com.qleex.clientnotes.enums.VisitPhotoType
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface VisitPhotoRepository : JpaRepository<VisitPhoto, UUID> {
    fun findByBookingIdAndMasterIdAndStatus(bookingId: UUID, masterId: UUID, status: VisitPhotoStatus): List<VisitPhoto>
    fun findByMasterIdAndClientIdAndStatusOrderByCreatedAtDesc(masterId: UUID, clientId: UUID, status: VisitPhotoStatus): List<VisitPhoto>
    fun countByBookingIdAndTypeAndStatusIn(bookingId: UUID, type: VisitPhotoType, statuses: List<VisitPhotoStatus>): Long
    fun findByIdAndMasterId(id: UUID, masterId: UUID): VisitPhoto?
}
