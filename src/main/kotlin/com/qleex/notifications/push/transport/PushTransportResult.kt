package com.qleex.notifications.push.transport

import com.qleex.notifications.enums.FailureClass

sealed class PushTransportResult {
    data class Success(val providerMessageId: String? = null) : PushTransportResult()
    data class Failed(val statusCode: Int, val failureClass: FailureClass, val message: String) : PushTransportResult()
}
