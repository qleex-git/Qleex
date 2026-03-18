package com.qleex.common.response

data class ApiResponse<out T>(
    val success: Boolean,
    val data: T? = null,
    val message: String? = null,
    val error: String? = null,
    val errorCode: String? = null,
    val details: Map<String, String>? = null,
) {
    companion object {
        fun <T> success(data: T, message: String? = null) = ApiResponse(
            success = true,
            data = data,
            message = message,
        )

        fun error(error: String, errorCode: ErrorCode? = null, details: Map<String, String>? = null) = ApiResponse<Nothing>(
            success = false,
            error = error,
            errorCode = errorCode?.name,
            details = details,
        )
    }
}
