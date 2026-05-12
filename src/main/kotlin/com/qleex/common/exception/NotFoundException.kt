package com.qleex.common.exception

import com.qleex.common.response.ErrorCode

open class NotFoundException(
    message: String,
    val errorCode: ErrorCode = ErrorCode.NOT_FOUND,
) : RuntimeException(message)
