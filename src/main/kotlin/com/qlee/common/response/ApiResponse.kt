package com.qlee.common.response

data class ApiResponse<T>(
    val success: Boolean,
    val data: T? = null,
    val message: String? = null,
    val error: String? = null,
) {
    companion object {
        fun <T> success(data: T, message: String? = null) = ApiResponse(
            success = true,
            data = data,
            message = message,
        )

        fun error(error: String) = ApiResponse<Nothing>(
            success = false,
            error = error,
        )
    }
}
