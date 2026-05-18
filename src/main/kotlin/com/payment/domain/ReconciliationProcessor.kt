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
        zombies.forEach {
            it.transitTo(PaymentStatus.PROCESSING)
            // 💡 JPA 더티체킹이 아닌 명시적 save로 영속화
            paymentRepository.save(it)
        }
        return zombies
    }

    @Transactional
    fun processGatheredResults(results: List<Pair<String, PgQueryResult>>) {
        if (results.isEmpty()) return

        // 단일 트랜잭션 내에서 처리하므로 커넥션 풀을 1번만, 짧게 점유합니다!
        for ((orderId, result) in results) {
            val tx = paymentRepository.findById(orderId) ?: continue

            when (result) {
                is PgQueryResult.Success -> tx.transitTo(PaymentStatus.SUCCESS)
                is PgQueryResult.Failed -> tx.transitTo(PaymentStatus.FAILED)
                is PgQueryResult.NotFound -> tx.recordFake404()
                is PgQueryResult.Timeout, is PgQueryResult.Error -> tx.markAsFailedByWorker() 
            }
            // 💡 JPA 더티체킹이 아닌 명시적 save로 영속화
            paymentRepository.save(tx)
        }
    }
}
