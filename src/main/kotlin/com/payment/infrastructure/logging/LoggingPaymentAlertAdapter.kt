package com.payment.infrastructure.logging

import com.payment.domain.PaymentTransaction
import com.payment.port.PaymentAlertPort
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

@Component
class LoggingPaymentAlertAdapter : PaymentAlertPort {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun notifyManualIntervention(transaction: PaymentTransaction, reason: String) {
        log.warn(
            "payment_manual_intervention orderId={} status={} retryCount={} pgQueryCount={} cancelRetryCount={} reason={}",
            transaction.orderId,
            transaction.status,
            transaction.retryCount,
            transaction.pgQueryCount,
            transaction.cancelRetryCount,
            reason,
        )
    }

    override fun notifyManualRefundRequired(transaction: PaymentTransaction, reason: String) {
        log.error(
            "payment_manual_refund_required orderId={} status={} retryCount={} pgQueryCount={} cancelRetryCount={} reason={}",
            transaction.orderId,
            transaction.status,
            transaction.retryCount,
            transaction.pgQueryCount,
            transaction.cancelRetryCount,
            reason,
        )
    }
}
