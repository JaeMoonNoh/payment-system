package com.payment.domain

import com.payment.port.PgClient
import com.payment.port.PgQueryResult
import kotlinx.coroutines.*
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
    fun processGatheredResults(results: List<Pair<String, PgQueryResult>>) {
        if (results.isEmpty()) return

        // 단일 트랜잭션 내에서 처리하므로 커넥션 풀을 1번만, 짧게 점유합니다!
        for ((orderId, result) in results) {
            val tx = paymentRepository.findById(orderId).orElse(null) ?: continue

            when (result) {
                is PgQueryResult.Success -> tx.transitTo(PaymentStatus.SUCCESS)
                is PgQueryResult.Failed -> tx.transitTo(PaymentStatus.FAILED)
                is PgQueryResult.NotFound -> tx.recordFake404()
                is PgQueryResult.Timeout, is PgQueryResult.Error -> tx.markAsFailedByWorker() 
            }
        }
    }
}

@Component
class ReconciliationWorker(
    private val processor: ReconciliationProcessor,
    private val pgClient: PgClient
) : org.springframework.context.SmartLifecycle {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    private var isRunning = false
    private val isShuttingDown = java.util.concurrent.atomic.AtomicBoolean(false)
    
    private val workerScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
    private var activeJob: kotlinx.coroutines.Job? = null

    override fun start() {
        log.info("🚀 ReconciliationWorker 가동 시작")
        isRunning = true
        isShuttingDown.set(false)

        activeJob = workerScope.launch {
            while (isRunning && !isShuttingDown.get()) {
                val traceId = java.util.UUID.randomUUID().toString().replace("-", "worker")
                
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.slf4j.MDCContext(mapOf("traceId" to traceId))) {
                        log.info("▶️ 좀비 트랜잭션 치유 워커(ReconciliationWorker) 배치 실행 시작")
                        healZombies()
                        log.info("⏹️ 치유 워커 배치 실행 종료")
                    }
                    kotlinx.coroutines.delay(10000)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    log.info("ReconciliationWorker 코루틴 정상 취소됨")
                    break
                } catch (e: Exception) {
                    log.error("🚨 ReconciliationWorker 실행 중 에러 발생", e)
                    kotlinx.coroutines.delay(5000)
                }
            }
        }
    }

    override fun stop() {
        log.info("🛑 Graceful Shutdown 감지: 신규 배치 진입을 차단하고 현재 배치를 대기합니다 (ReconciliationWorker)...")
        isShuttingDown.set(true)

        runBlocking {
            activeJob?.join()
            workerScope.cancel()
        }

        isRunning = false
        log.info("✅ ReconciliationWorker 현재 배치 완료 및 안전 종료 성공.")
    }

    override fun stop(callback: Runnable) {
        stop()
        callback.run()
    }

    override fun isRunning(): Boolean = isRunning

    override fun getPhase(): Int = Integer.MAX_VALUE

    suspend fun healZombies() = coroutineScope {
        val zombies = processor.claimZombies(100) // 한 번에 최대 100건만 가져옴

        if (zombies.isEmpty()) return@coroutineScope

        // 1. [Scatter] 외부 통신만 병렬 처리 (DB 커넥션 미사용)
        val apiResults = zombies.map { tx ->
            async {
                val result = try {
                    pgClient.checkStatus(tx.orderId)
                } catch (e: Exception) {
                    PgQueryResult.Error("PG 통신 에러: ${e.message}")
                }
                
                tx.orderId to result
            }
        }.awaitAll() // 100건 비동기 완료 대기
        
        // 2. [Gather] 수집된 결과를 단일 트랜잭션으로 일괄 처리
        processor.processGatheredResults(apiResults)
    }
}