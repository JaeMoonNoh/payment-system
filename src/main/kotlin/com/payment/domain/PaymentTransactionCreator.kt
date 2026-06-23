package com.payment.domain

import com.payment.port.PaymentRepositoryPort
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class PaymentTransactionCreator(
    private val paymentRepository: PaymentRepositoryPort,
) {
    /**
     * PENDING 트랜잭션 생성을 시도합니다.
     * 이미 활성 건이 있으면 그 orderId를 포함한 AlreadyExists를 반환합니다.
     */
    @Transactional
    fun createPending(userId: Long, cartId: Long): CreatePendingResult {
        val activeOrder = paymentRepository.findActiveByUserIdAndCartId(userId, cartId)
        if (activeOrder != null) {
            return CreatePendingResult.AlreadyExists(activeOrder.orderId)
        }

        return try {
            val transaction = PaymentTransaction(
                orderId = UUID.randomUUID().toString(),
                userId = userId,
                cartId = cartId,
            )
            val saved = paymentRepository.saveAndFlush(transaction)
            CreatePendingResult.Created(saved)
        } catch (e: DataIntegrityViolationException) {
            // TOCTOU 방어: 유니크 인덱스 충돌 시 Conflict 처리
            val activeOrder = paymentRepository.findActiveByUserIdAndCartId(userId, cartId)
            CreatePendingResult.AlreadyExists(activeOrder?.orderId ?: "unknown")
        }
    }
}
