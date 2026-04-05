package com.qleex.salons.dto

data class SetSalonMasterVacationResultDto(
    val salonMaster: SalonMasterDto,
    val affectedBookingsCount: Int,
)
