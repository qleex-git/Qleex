package com.qleex.admin.dto

data class AuditPageDto(
    val items: List<AuditEventDto>,
    val totalElements: Long,
    val page: Int,
    val size: Int,
)
