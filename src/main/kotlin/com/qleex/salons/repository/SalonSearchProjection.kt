package com.qleex.salons.repository

import java.time.Instant
import java.util.UUID

/**
 * Flat projection for `SalonRepository.searchSalons`. Kept separate from
 * SalonDto so the native query can skip loading the entity graph.
 *
 * Mirrors `MasterSearchProjection` conventions (Spring Data alias getters).
 */
interface SalonSearchProjection {
    fun getId(): UUID
    fun getName(): String
    fun getLogoUrl(): String?
    fun getPrimaryColor(): String
    fun getDescription(): String?
    fun getCity(): String?
    fun getAddress(): String?
    fun getShortAddress(): String?
    fun getLandmark(): String?
    fun getLatitude(): Double?
    fun getLongitude(): Double?
    fun getPrecisionLevel(): String
    fun getMasterCount(): Int
    fun getAvgRating(): Double?
    fun getReviewCount(): Long
    fun getCreatedAt(): Instant

    /** Distance from the caller's (lat, lng) when provided, in metres. */
    fun getDistanceMeters(): Double?
}
