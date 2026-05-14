package com.payment

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

@EnableScheduling
@SpringBootApplication
class PaymentCoreApplication

fun main(args: Array<String>) {
	runApplication<PaymentCoreApplication>(*args)
}
