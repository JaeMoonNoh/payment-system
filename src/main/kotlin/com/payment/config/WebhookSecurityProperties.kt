package com.payment.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component

@Component
@ConfigurationProperties(prefix = "payment.webhook.security")
class WebhookSecurityProperties {
    var allowedClockSkewSeconds: Long = 300

    fun requireAllowedClockSkewSeconds(): Long {
        require(allowedClockSkewSeconds > 0) {
            "payment.webhook.security.allowed-clock-skew-seconds must be positive"
        }
        return allowedClockSkewSeconds
    }
}
