package com.payment.port

import com.payment.domain.PaymentTransaction

interface PaymentAlertPort {
    fun notifyManualIntervention(transaction: PaymentTransaction, reason: String)
    fun notifyManualRefundRequired(transaction: PaymentTransaction, reason: String)
}
