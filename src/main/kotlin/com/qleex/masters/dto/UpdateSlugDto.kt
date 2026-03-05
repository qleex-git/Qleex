package com.qleex.masters.dto

import jakarta.validation.constraints.NotBlank

data class UpdateSlugDto(@field:NotBlank val slug: String)
