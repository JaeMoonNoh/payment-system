package com.payment.domain

import com.payment.port.PaymentRepositoryPort
import com.payment.port.PgQueryResult
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class ReconciliationProcessor(
    private val paymentRepository: PaymentRepositoryPort
) {
    @Transactional
    fun claimZombies(limit: Int): List<PaymentTransaction> {
        val zombies = paymentRepository.findZombiesAndLock(limit)
        val claimed = mutableListOf<PaymentTransaction>()

        zombies.forEach {
            val shouldProcess = it.claimForReconciliation()
            // 💡 JPA 더티체킹이 아닌 명시적 save로 영속화
            val saved = paymentRepository.save(it)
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

            when (result) {
                is PgQueryResult.Success -> tx.transitTo(PaymentStatus.SUCCESS)
                is PgQueryResult.Failed -> tx.transitTo(PaymentStatus.FAILED)
                is PgQueryResult.NotFound -> tx.recordFake404()
                is PgQueryResult.Timeout, is PgQueryResult.Error -> tx.releaseForReconciliationRetry()
            }

            paymentRepository.saveIfStatus(tx, expectedStatus = PaymentStatus.PROCESSING)
        }
    }
}
