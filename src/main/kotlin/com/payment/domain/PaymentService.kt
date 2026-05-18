package com.payment.domain

import com.payment.port.PgApprovalResult
import com.payment.port.PaymentGatewayPort
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID



@Service
class PaymentService(
    private val transactionCreator: PaymentTransactionCreator,
    private val resultApplier: PaymentResultApplier,
    private val paymentRepository: PaymentRepository,
    private val paymentGateway: PaymentGatewayPort,
) {
    // 💡 Controller부터 여기로 이어질 suspend 함수 (코루틴)
    suspend fun authorize(userId: Long, cartId: Long): AuthorizationResult {
        
        // ── TX 1: 이중 결제 확인 + PENDING 생성 ──
        val transaction = transactionCreator.createPending(userId, cartId)
            ?: return findActiveConflict(userId, cartId)

        // ── No TX Area: PG사 승인 API 호출 (suspend로 스레드 논블로킹) ──
        val pgResult = paymentGateway.requestApproval(transaction.orderId)

        // ── TX 2: PG 응답에 따른 상태 반영 ──
        return resultApplier.apply(transaction.orderId, pgResult)
    }

    private fun findActiveConflict(userId: Long, cartId: Long): AuthorizationResult {
        val activeOrder = paymentRepository.findActiveByUserIdAndCartId(userId, cartId)
        return AuthorizationResult.Conflict(activeOrder?.orderId ?: "unknown")
    }

    @Transactional
    fun syncWebhookStatus(orderId: String, newStatusString: String) {
        // 1. 문자열로 온 상태를 도메인 객체(enum)로 변환
        val newStatus = when (newStatusString.uppercase()) {
            "SUCCESS", "DONE" -> PaymentStatus.SUCCESS
            "FAILED", "CANCELED" -> PaymentStatus.FAILED
            else -> {
                // 토스페이먼츠 등에서 알 수 없는 상태값이 오면 무시하거나 에러 로깅
                return
            }
        }

        // 2. 이미 구현해 두신 멱등적 업데이트 쿼리(updateStatusWithCondition)를 재활용합니다!
        // PENDING 상태일 때만 새로운 상태로 덮어쓰도록 하여, 
        // 클라이언트 응답 처리가 먼저 끝나 SUCCESS가 된 건을 다시 건드리지 않도록 방어합니다.
        val updatedCount = paymentRepository.updateStatusWithCondition(
            orderId = orderId,
            expectedStatus = PaymentStatus.PENDING,
            newStatus = newStatus
        )
        
        if (updatedCount == 0) {
            // 변경된 로우가 0이라는 것은 이미 처리 완료(SUCCESS/FAILED)되었거나
            // 아예 존재하지 않는 주문번호라는 의미입니다. (멱등성 보장 성공!)
        }
    }
}