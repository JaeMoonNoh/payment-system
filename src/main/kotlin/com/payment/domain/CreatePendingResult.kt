package com.payment.domain

/**
 * PaymentTransactionCreator.createPending()의 결과를 표현하는 도메인 타입.
 * nullable 대신 sealed class를 사용하여 "왜 생성되지 않았는지"까지 명시합니다.
 */
sealed class CreatePendingResult {
    /** PENDING 트랜잭션이 정상 생성됨 */
    data class Created(val transaction: PaymentTransaction) : CreatePendingResult()

    /** 동일 userId+cartId로 이미 활성(PENDING/PROCESSING) 건이 존재함 */
    data class AlreadyExists(val existingOrderId: String) : CreatePendingResult()
}
