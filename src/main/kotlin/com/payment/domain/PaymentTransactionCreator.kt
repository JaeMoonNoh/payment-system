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
    @Transactional
    fun createPending(userId: Long, cartId: Long): PaymentTransaction? {
        val activeOrder = paymentRepository.findActiveByUserIdAndCartId(userId, cartId)
        if (activeOrder != null) return null

        return try {
            val transaction = PaymentTransaction(
                orderId = UUID.randomUUID().toString(),
                userId = userId,
                cartId = cartId,
            )
            paymentRepository.save(transaction)
        } catch (e: DataIntegrityViolationException) {
            null // TOCTOU 방어: 유니크 인덱스 충돌 시 500이 아닌 Conflict 처리를 위해 null 반환
        }
    }
}
