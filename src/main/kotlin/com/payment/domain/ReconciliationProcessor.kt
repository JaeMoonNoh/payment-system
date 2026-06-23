package com.payment.domain

import com.payment.port.PaymentRepositoryPort
import com.payment.port.PaymentAlertPort
import com.payment.port.PgQueryResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class ReconciliationProcessor(
    private val paymentRepository: PaymentRepositoryPort,
    private val paymentAlertPort: PaymentAlertPort,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun claimZombies(limit: Int): List<PaymentTransaction> {
        val zombies = paymentRepository.findZombiesAndLock(limit)
        val claimed = mutableListOf<PaymentTransaction>()

        zombies.forEach {
            val previousStatus = it.status
            val shouldProcess = it.claimForReconciliation()
            // 💡 JPA 더티체킹이 아닌 명시적 save로 영속화
            val saved = paymentRepository.save(it)
            logTransition(saved, previousStatus, "reconciliation_claim")
            if (saved.status == PaymentStatus.MANUAL_INTERVENTION) {
                paymentAlertPort.notifyManualIntervention(saved, "reconciliation claim limit reached")
            }
            if (shouldProcess) {
                claimed += saved
            }
        }

        return claimed
    }

    @Transactional
    fun processGatheredResults(results: List<Pair<String, PgQueryResult>>) {
        if (results.isEmpty()) return

        // 단일 트랜잭션 내에서 처리하므로 커넥션 풀을 1번만, 짧게 점유합니다!
        for ((orderId, result) in results) {
            val tx = paymentRepository.findById(orderId) ?: continue
            if (tx.status != PaymentStatus.PROCESSING) continue

            val previousStatus = tx.status
            val reason = result.reasonForLog()
            when (result) {
                is PgQueryResult.Success -> tx.transitTo(PaymentStatus.SUCCESS)
                is PgQueryResult.Failed -> tx.transitTo(PaymentStatus.FAILED)
                is PgQueryResult.NotFound -> tx.recordFake404()
                is PgQueryResult.Timeout, is PgQueryResult.Error -> tx.releaseForReconciliationRetry()
            }

            val rows = paymentRepository.saveIfStatus(tx, expectedStatus = PaymentStatus.PROCESSING)
            if (rows > 0) {
                logTransition(tx, previousStatus, reason)
                if (tx.status == PaymentStatus.MANUAL_INTERVENTION) {
                    paymentAlertPort.notifyManualIntervention(tx, reason)
                }
            }
        }
    }

    private fun PgQueryResult.reasonForLog(): String =
        when (this) {
            is PgQueryResult.Success -> "pg_query_success"
            is PgQueryResult.Failed -> "pg_query_failed"
            is PgQueryResult.NotFound -> "pg_query_not_found"
            is PgQueryResult.Timeout -> "pg_query_timeout"
            is PgQueryResult.Error -> "pg_query_error"
        }

    private fun logTransition(
        transaction: PaymentTransaction,
        previousStatus: PaymentStatus,
        reason: String,
    ) {
        if (previousStatus == transaction.status) return

        log.info(
            "payment_status_transition orderId={} from={} to={} reason={} retryCount={} pgQueryCount={} cancelRetryCount={}",
            transaction.orderId,
            previousStatus,
            transaction.status,
            reason,
            transaction.retryCount,
            transaction.pgQueryCount,
            transaction.cancelRetryCount,
        )
    }
}
