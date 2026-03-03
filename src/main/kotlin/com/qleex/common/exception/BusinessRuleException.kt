package com.qleex.common.exception

import com.qleex.common.response.ErrorCode

class BusinessRuleException(
    message: String,
    val errorCode: ErrorCode = ErrorCode.BUSINESS_RULE,
) : RuntimeException(message)
