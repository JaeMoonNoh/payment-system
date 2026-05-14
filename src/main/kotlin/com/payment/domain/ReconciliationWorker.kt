package com.payment.domain

import com.payment.port.PgClient
import com.payment.port.PgQueryResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.scheduling.annotation.Scheduled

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
    // 💡 스프링 스케줄러가 호출할 수 있는 일반(Non-suspend) 진입점 생성!
    @Scheduled(fixedDelay = 10000) // 10초(10000ms) 간격으로 실행
    fun runScheduledWorker() = runBlocking {
        healZombies()
    }

    // 기존에 작성하신 완벽한 비동기 로직은 그대로 둡니다.
    suspend fun healZombies() = coroutineScope {
        val zombies = processor.claimZombies(100) // 한 번에 최대 100건만 가져옴

        if (zombies.isEmpty()) return@coroutineScope

        val jobs = zombies.map { tx ->
            async {
                val result = try {
                    pgClient.checkStatus(tx.orderId)
                } catch (e: Exception) {
                    PgQueryResult.Error("PG 통신 에러: ${e.message}")
                }
                
                processor.processResult(tx.orderId, result)
            }
        }
        
        jobs.awaitAll()
    }
}