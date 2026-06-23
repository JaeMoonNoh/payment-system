package com.payment.support

import com.payment.domain.PaymentTransaction
import com.payment.port.PaymentAlertPort

class FakePaymentAlertPort : PaymentAlertPort {
    val manualInterventionAlerts = mutableListOf<AlertRecord>()
    val manualRefundRequiredAlerts = mutableListOf<AlertRecord>()

    override fun notifyManualIntervention(transaction: PaymentTransaction, reason: String) {
        manualInterventionAlerts += AlertRecord(transaction.orderId, reason)
    }

    override fun notifyManualRefundRequired(transaction: PaymentTransaction, reason: String) {
        manualRefundRequiredAlerts += AlertRecord(transaction.orderId, reason)
    }
}

data class AlertRecord(
    val orderId: String,
    val reason: String,
)
