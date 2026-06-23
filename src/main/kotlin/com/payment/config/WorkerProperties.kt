package com.payment.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component

@Component
@ConfigurationProperties(prefix = "payment.worker")
data class WorkerProperties(
    var enabled: Boolean = true,
    var batchSize: Int = 100,
    var pollingDelayMs: Long = 10000
)
