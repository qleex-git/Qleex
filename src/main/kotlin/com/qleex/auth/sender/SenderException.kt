package com.qleex.auth.sender

class SenderException(
    val provider: String,
    val errorCode: String?,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
