package com.qlee.common.exception

import com.qlee.common.response.ErrorCode

class BusinessRuleException(
    message: String,
    val errorCode: ErrorCode = ErrorCode.BUSINESS_RULE,
) : RuntimeException(message)
