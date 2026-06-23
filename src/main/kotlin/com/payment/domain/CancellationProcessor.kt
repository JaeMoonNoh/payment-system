package com.payment.domain

import com.payment.port.PaymentRepositoryPort
import com.payment.port.PaymentAlertPort
import com.payment.port.PgCancelResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 트랜잭션(TX) 경계를 관리하는 망취소 전용 프로세서
 */
@Service
class CancellationProcessor(
    private val paymentRepository: PaymentRepositoryPort,
    private val paymentAlertPort: PaymentAlertPort,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // [TX 5] 취소 대상 데이터 선점 (DB 커넥션 즉시 반납)
    @Transactional
    fun claimCancellations(limit: Int): List<PaymentTransaction> {
        return paymentRepository.findCancellationsAndLock(limit)
    }

    // [TX 6] 외부 통신(취소) 결과를 DB에 최종 동기화
    @Transactional
    fun processGatheredResults(results: List<Pair<String, PgCancelResult>>) {
        // 1. 성공한 건들: 복잡한 로직이 필요 없으므로 Bulk Update로 성능 극대화
        val successIds = results.filter { it.second is PgCancelResult.Success }.map { it.first }
        if (successIds.isNotEmpty()) {
            val rows = paymentRepository.updateStatusBulkWithCondition(
                orderIds = successIds,
                expectedStatus = PaymentStatus.CANCEL_PENDING,
                newStatus = PaymentStatus.CANCELED,
            )
            if (rows > 0) {
                log.info(
                    "payment_cancel_bulk_transition from={} to={} reason={} affectedRows={} orderIds={}",
                    PaymentStatus.CANCEL_PENDING,
                    PaymentStatus.CANCELED,
                    "cancel_success",
                    rows,
                    successIds,
                )
            }
        }

        // 2. 실패한 건들: 카운터 증가 등 엔티티 내부의 도메인 로직이 필요하므로 직접 호출
        val failedResults = results.filter { it.second !is PgCancelResult.Success }
        for ((orderId, result) in failedResults) {
            val tx = paymentRepository.findById(orderId) ?: continue
            if (tx.status != PaymentStatus.CANCEL_PENDING) continue
            val previousStatus = tx.status
            // 💡 여기서 드디어 테스트가 기대하는 '카운터 증가 후 CANCEL_PENDING 유지' 로직이 실행됩니다!
            tx.markAsCancelFailed()
            val rows = paymentRepository.saveIfStatus(tx, expectedStatus = PaymentStatus.CANCEL_PENDING)
            if (rows > 0) {
                val reason = result.reasonForLog()
                logTransition(tx, previousStatus, reason)
                if (tx.status == PaymentStatus.MANUAL_REFUND_REQUIRED) {
                    paymentAlertPort.notifyManualRefundRequired(tx, reason)
                }
            }
        }
    }

    private fun PgCancelResult.reasonForLog(): String =
        when (this) {
            is PgCancelResult.Success -> "cancel_success"
            is PgCancelResult.Failed -> "cancel_failed"
            is PgCancelResult.Error -> "cancel_error"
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
