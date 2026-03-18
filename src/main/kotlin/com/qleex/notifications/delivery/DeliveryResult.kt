package com.qleex.notifications.delivery

import com.qleex.notifications.enums.FailureClass

sealed class DeliveryResult {
    data class Sent(val providerMessageId: String? = null) : DeliveryResult()
    data class Failed(val failureClass: FailureClass, val message: String) : DeliveryResult()
}
