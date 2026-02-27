package com.qlee.common.exception

import com.qlee.common.response.ErrorCode

class NotFoundException(
    message: String,
    val errorCode: ErrorCode = ErrorCode.NOT_FOUND,
) : RuntimeException(message)
