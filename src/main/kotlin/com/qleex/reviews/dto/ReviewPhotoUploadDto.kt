package com.qleex.reviews.dto

data class ReviewPhotoUploadDto(val contentType: String)

data class ReviewPhotoUploadResult(val uploadUrl: String, val storageKey: String)
