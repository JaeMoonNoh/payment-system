package com.payment.domain

import com.payment.port.PaymentGatewayPort
import org.springframework.stereotype.Service

/**
 * 결제 승인 오케스트레이터 — "What" 중심 선언적 설계.
 *
 * 이 서비스는 구체적인 데이터 조작 방식(How)을 알지 못합니다.
 * 오직 비즈니스 흐름(What)만 조율합니다:
 *   1. PENDING 생성을 시도한다
 *   2. 충돌이면 중단한다
 *   3. PG사에 승인을 요청한다
 *   4. 결과를 반영한다
 */
@Service
class PaymentService(
    private val transactionCreator: PaymentTransactionCreator,
    private val resultApplier: PaymentResultApplier,
    private val paymentGateway: PaymentGatewayPort,
) {
    suspend fun authorize(userId: Long, cartId: Long): AuthorizationResult {
        // ── TX 1: 이중 결제 확인 + PENDING 생성 ──
        val pendingResult = transactionCreator.createPending(userId, cartId)

        val transaction = when (pendingResult) {
            is CreatePendingResult.Created -> pendingResult.transaction
            is CreatePendingResult.AlreadyExists -> return AuthorizationResult.Conflict(pendingResult.existingOrderId)
        }

        // ── No TX Area: PG사 승인 API 호출 (suspend로 스레드 논블로킹) ──
        val pgResult = paymentGateway.requestApproval(transaction.orderId)

        // ── TX 2: PG 응답에 따른 상태 반영 ──
        return resultApplier.apply(transaction.orderId, pgResult)
    }
}