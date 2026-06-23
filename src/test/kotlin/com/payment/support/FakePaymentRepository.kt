package com.payment.support

import com.payment.domain.PaymentStatus
import com.payment.domain.PaymentTransaction
import com.payment.port.PaymentRepositoryPort
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * 인메모리 Fake 리포지토리 — Spring Context/DB 없이 순수 상태 기반 단위 테스트를 가능하게 합니다.
 *
 * 설계 원칙:
 * - ConcurrentHashMap으로 영속성을 시뮬레이션
 * - save/findById 시 Deep Copy를 수행하여, JPA Adapter처럼 "저장소와 호출자가 별도 객체"를 보장
 *   → save()를 빼먹으면 테스트가 실패하도록 만들어, 실수를 조기 감지합니다.
 * - updateStatusWithCondition/updateStatusBulk은 SQL이 도메인 로직을 우회하여 직접 상태를 변경하는
 *   동작을 재현합니다. (새 인스턴스를 생성하여 protected set 제약을 우회)
 */
class FakePaymentRepository : PaymentRepositoryPort {

    private val store = ConcurrentHashMap<String, PaymentTransaction>()

    // ── 테스트 헬퍼: 내부 저장소 직접 조회 (검증용) ──
    fun storedCount(): Int = store.size

    override fun save(transaction: PaymentTransaction): PaymentTransaction {
        val copy = deepCopy(transaction)
        store[copy.orderId] = copy
        return deepCopy(copy)
    }

    override fun saveAndFlush(transaction: PaymentTransaction): PaymentTransaction =
        save(transaction)

    override fun saveIfStatus(
        transaction: PaymentTransaction,
        expectedStatus: PaymentStatus,
    ): Int {
        val current = store[transaction.orderId] ?: return 0
        if (current.status != expectedStatus) return 0

        val copy = deepCopy(transaction)
        store[copy.orderId] = copy
        return 1
    }

    override fun findById(orderId: String): PaymentTransaction? {
        return store[orderId]?.let { deepCopy(it) }
    }

    override fun findActiveByUserIdAndCartId(
        userId: Long,
        cartId: Long,
        statuses: List<PaymentStatus>
    ): PaymentTransaction? {
        return store.values
            .find { it.userId == userId && it.cartId == cartId && it.status in statuses }
            ?.let { deepCopy(it) }
    }

    /**
     * SQL의 조건부 UPDATE를 시뮬레이션합니다.
     * 현재 상태가 expectedStatus일 때만 newStatus로 변경하고, 변경된 행 수를 반환합니다.
     */
    override fun updateStatusWithCondition(
        orderId: String,
        expectedStatus: PaymentStatus,
        newStatus: PaymentStatus,
    ): Int {
        val tx = store[orderId] ?: return 0
        if (tx.status != expectedStatus) return 0

        // SQL이 도메인 로직을 우회하여 직접 상태를 변경하는 동작 재현
        store[orderId] = PaymentTransaction(
            orderId = tx.orderId,
            userId = tx.userId,
            cartId = tx.cartId,
            status = newStatus,
            retryCount = tx.retryCount,
            pgQueryCount = tx.pgQueryCount,
            cancelRetryCount = tx.cancelRetryCount,
            createdAt = tx.createdAt,
            updatedAt = LocalDateTime.now()
        )
        return 1
    }

    /**
     * 좀비 트랜잭션 조회를 시뮬레이션합니다.
     * - PENDING 상태이면서 3분 이상 경과
     * - PROCESSING 상태이면서 10분 이상 경과
     */
    override fun findZombiesAndLock(limit: Int): List<PaymentTransaction> {
        val now = LocalDateTime.now()
        return store.values
            .filter {
                (it.status == PaymentStatus.PENDING && it.createdAt.isBefore(now.minusMinutes(3))) ||
                (it.status == PaymentStatus.PROCESSING && it.updatedAt.isBefore(now.minusMinutes(10)))
            }
            .sortedBy { it.createdAt }
            .take(limit)
            .map { deepCopy(it) }
    }

    /**
     * 망취소 대기열 조회를 시뮬레이션합니다.
     */
    override fun findCancellationsAndLock(limit: Int): List<PaymentTransaction> {
        return store.values
            .filter { it.status == PaymentStatus.CANCEL_PENDING }
            .sortedBy { it.updatedAt }
            .take(limit)
            .map { deepCopy(it) }
    }

    /**
     * SQL의 Bulk UPDATE를 시뮬레이션합니다.
     */
    override fun updateStatusBulk(orderIds: List<String>, status: PaymentStatus): Int {
        var count = 0
        for (orderId in orderIds) {
            val tx = store[orderId] ?: continue
            store[orderId] = PaymentTransaction(
                orderId = tx.orderId,
                userId = tx.userId,
                cartId = tx.cartId,
                status = status,
                retryCount = tx.retryCount,
                pgQueryCount = tx.pgQueryCount,
                cancelRetryCount = tx.cancelRetryCount,
                createdAt = tx.createdAt,
                updatedAt = LocalDateTime.now()
            )
            count++
        }
        return count
    }

    override fun updateStatusBulkWithCondition(
        orderIds: List<String>,
        expectedStatus: PaymentStatus,
        newStatus: PaymentStatus,
    ): Int {
        var count = 0
        for (orderId in orderIds) {
            val tx = store[orderId] ?: continue
            if (tx.status != expectedStatus) continue

            store[orderId] = PaymentTransaction(
                orderId = tx.orderId,
                userId = tx.userId,
                cartId = tx.cartId,
                status = newStatus,
                retryCount = tx.retryCount,
                pgQueryCount = tx.pgQueryCount,
                cancelRetryCount = tx.cancelRetryCount,
                createdAt = tx.createdAt,
                updatedAt = LocalDateTime.now()
            )
            count++
        }
        return count
    }

    override fun deleteAll() {
        store.clear()
    }

    // ── Private: 저장소와 호출자 사이 객체 격리를 위한 Deep Copy ──
    private fun deepCopy(tx: PaymentTransaction): PaymentTransaction {
        return PaymentTransaction(
            orderId = tx.orderId,
            userId = tx.userId,
            cartId = tx.cartId,
            status = tx.status,
            retryCount = tx.retryCount,
            pgQueryCount = tx.pgQueryCount,
            cancelRetryCount = tx.cancelRetryCount,
            createdAt = tx.createdAt,
            updatedAt = tx.updatedAt
        )
    }
}
