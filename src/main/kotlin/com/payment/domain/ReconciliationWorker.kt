package com.payment.domain

import com.payment.port.PgClient
import com.payment.port.PgQueryResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class ReconciliationProcessor(
    private val paymentRepository: PaymentRepository
) {
    @Transactional
    fun claimZombies(limit: Int): List<PaymentTransaction> {
        val zombies = paymentRepository.findZombiesAndLock(limit)
        zombies.forEach {
            it.transitTo(PaymentStatus.PROCESSING)
        }
        return zombies
    }

    @Transactional
    fun processResult(orderId: String, result: PgQueryResult) {
        val tx = paymentRepository.findById(orderId).orElse(null) ?: return

        when (result) {
            is PgQueryResult.Success -> tx.transitTo(PaymentStatus.SUCCESS)
            is PgQueryResult.Failed -> tx.transitTo(PaymentStatus.FAILED)
            is PgQueryResult.NotFound -> tx.recordFake404()
            // 💡 Timeout과 Error는 모두 워커 실패로 간주하여 Poison Pill 카운터를 누적합니다.
            is PgQueryResult.Timeout, is PgQueryResult.Error -> tx.markAsFailedByWorker() 
        }
    }
}

@Component
class ReconciliationWorker(
    private val processor: ReconciliationProcessor,
    private val pgClient: PgClient
) {
    suspend fun healZombies() = coroutineScope {
        val zombies = processor.claimZombies(100)

        if (zombies.isEmpty()) return@coroutineScope

        val jobs = zombies.map { tx ->
            async {
                val result = try {
                    pgClient.checkStatus(tx.orderId)
                } catch (e: Exception) {
                    PgQueryResult.Error("PG 통신 에러: ${e.message}") // 💡 Error 객체 사용
                }
                
                processor.processResult(tx.orderId, result)
            }
        }
        
        jobs.awaitAll()
    }
}