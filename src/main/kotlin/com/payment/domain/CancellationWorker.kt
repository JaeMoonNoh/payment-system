package com.payment.domain

import com.payment.port.PgCancelResult
import com.payment.port.PgClient
import kotlinx.coroutines.*
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 트랜잭션(TX) 경계를 관리하는 망취소 전용 프로세서 (변경 없음)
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
 * 💡 SmartLifecycle을 구현하여 완벽한 Graceful Shutdown을 지원하도록 업그레이드!
 */
@Component
class CancellationWorker(
    private val processor: CancellationProcessor,
    private val pgClient: PgClient
) : SmartLifecycle {

    private val log = LoggerFactory.getLogger(javaClass)

    // 워커의 실행 상태를 관리하는 변수들
    private var isRunning = false
    private val isShuttingDown = AtomicBoolean(false)
    
    // 워커 전용 코루틴 스코프 (비즈니스 로직에 영향받지 않도록 분리)
    private val workerScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var activeJob: Job? = null

    /**
     * 1. 시작: 기존 @Scheduled를 대체하며, 스프링 기동 시 루프를 시작합니다.
     */
    override fun start() {
        log.info("🚀 CancellationWorker 가동 시작")
        isRunning = true
        isShuttingDown.set(false)

        activeJob = workerScope.launch {
            // 종료 시그널(isShuttingDown)이 오기 전까지 무한 반복
            while (isRunning && !isShuttingDown.get()) {
                // 💡 워커 루프 1회당 고유한 Trace ID 발급 (MDC 주입)
                val traceId = java.util.UUID.randomUUID().toString().replace("-", "worker")
                
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.slf4j.MDCContext(mapOf("traceId" to traceId))) {
                        log.info("▶️ 망취소 워커(CancellationWorker) 배치 실행 시작")
                        processCancellations()
                        log.info("⏹️ 망취소 워커 배치 실행 종료")
                    }
                    delay(10000) // 기존 @Scheduled(fixedDelay = 10000)를 대체하는 10초 대기
                } catch (e: CancellationException) {
                    log.info("CancellationWorker 코루틴 정상 취소됨")
                    break
                } catch (e: Exception) {
                    log.error("🚨 CancellationWorker 실행 중 에러 발생", e)
                    delay(5000) // 에러 시 폭주 방지를 위해 잠시 대기
                }
            }
        }
    }

    /**
     * 2. 종료: SIGTERM 수신 시 안전하게 현재 배치를 마무리하고 대기합니다.
     */
    override fun stop() {
        log.info("🛑 Graceful Shutdown 감지: 신규 배치 진입을 차단하고 현재 배치를 대기합니다...")
        
        isShuttingDown.set(true) // 1. 신규 루프 진입 차단

        // 2. 현재 처리 중인 processCancellations()가 끝날 때까지 블로킹
        runBlocking {
            activeJob?.join()
            workerScope.cancel() // 스코프 정리
        }

        // 💡 [핵심 변경] 반드시 블록이 끝난 후에 false를 대입해야 스프링이 안전함을 인지합니다.
        isRunning = false 
        
        log.info("✅ CancellationWorker 현재 배치 완료 및 안전 종료 성공.")
    }

    override fun stop(callback: Runnable) {
        stop()
        callback.run()
    }

    override fun isRunning(): Boolean = isRunning

    /**
     * 3. [핵심] 종료 우선순위 지정: DB 커넥션 풀(HikariCP)보다 먼저 종료되도록 강제합니다.
     */
    override fun getPhase(): Int = Integer.MAX_VALUE

    // =====================================================================
    // 기존 비즈니스 로직 (완벽하게 그대로 유지!)
    // =====================================================================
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