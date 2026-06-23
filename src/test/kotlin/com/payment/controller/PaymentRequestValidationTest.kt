package com.payment.controller

import jakarta.validation.Validation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PaymentRequestValidationTest {

    private val validator = Validation.buildDefaultValidatorFactory().validator

    @Test
    fun `결제 승인 요청의 userId와 cartId는 양수여야 한다`() {
        // given
        val request = PaymentRequest(userId = 0, cartId = -1)

        // when
        val violations = validator.validate(request)

        // then
        assertEquals(setOf("userId", "cartId"), violations.map { it.propertyPath.toString() }.toSet())
    }

    @Test
    fun `웹훅 payload의 orderId와 status는 비어있으면 안 된다`() {
        // given
        val payload = WebhookPayload(orderId = "", status = " ")

        // when
        val violations = validator.validate(payload)

        // then
        assertEquals(setOf("orderId", "status"), violations.map { it.propertyPath.toString() }.toSet())
    }

    @Test
    fun `유효한 결제 승인 요청은 validation 오류가 없다`() {
        // given
        val request = PaymentRequest(userId = 1, cartId = 100)

        // when
        val violations = validator.validate(request)

        // then
        assertTrue(violations.isEmpty())
    }
}
