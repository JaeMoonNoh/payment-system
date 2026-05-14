package com.payment.domain

import com.payment.port.PgCancelResult
import com.payment.port.PgClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 트랜잭션(TX) 경계를 관리하는 망취소 전용 프로세서
 */
@Service
class CancellationProcessor(
    private val paymentRepository: PaymentRepository
) {
    // [TX 5] 취소 대상 데이터 선점 (DB 커넥션 즉시 반납)
    @Transactional
    fun claimCancellations(limit: Int): List<PaymentTransaction> {
        return paymentRepository.findCancellationsAndLock(limit)
    }

    // [TX 6] 외부 통신(취소) 결과를 DB에 최종 동기화
    @Transactional
    fun processResult(orderId: String, result: PgCancelResult) {
        val tx = paymentRepository.findById(orderId).orElse(null) ?: return

        when (result) {
            is PgCancelResult.Success -> tx.transitTo(PaymentStatus.CANCELED)
            is PgCancelResult.Failed, is PgCancelResult.Error -> tx.markAsCancelFailed()
        }
    }
}

/**
 * 비즈니스 흐름과 외부 통신(No TX Area)을 오케스트레이션하는 망취소 워커
 */
@Component
class CancellationWorker(
    private val processor: CancellationProcessor,
    private val pgClient: PgClient
) {
    // 💡 2, 3, 4번 단계 적용: 스프링 스케줄러가 진입할 수 있는 다리(Bridge) 역할
    @Scheduled(fixedDelay = 10000)
    fun runScheduledWorker() = runBlocking {
        processCancellations()
    }

    // 기존 비즈니스 로직은 그대로 유지
    suspend fun processCancellations() = coroutineScope {
        // 1. 망취소 대상 선점 (락 해제)
        val targets = processor.claimCancellations(100)

        if (targets.isEmpty()) return@coroutineScope

        // 2. 외부 통신 [No TX Area] - 코루틴으로 병렬(Concurrent) 취소 요청
        val jobs = targets.map { tx ->
            async {
                val result = try {
                    pgClient.cancelPayment(tx.orderId)
                } catch (e: Exception) {
                    PgCancelResult.Error("네트워크 타임아웃/에러: ${e.message}")
                }
                
                // 3. 개별 건마다 짧은 트랜잭션으로 상태 보정
                processor.processResult(tx.orderId, result)
            }
        }
        
        // 모든 병렬 취소가 끝날 때까지 대기
        jobs.awaitAll()
    }
}