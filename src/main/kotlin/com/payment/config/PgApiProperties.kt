package com.payment.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component

@Component
@ConfigurationProperties(prefix = "pg.api")
class PgApiProperties {
    var key: String = ""

    fun requireKey(): String {
        require(key.isNotBlank()) {
            "pg.api.key must be provided from a secure external source"
        }
        return key
    }
}
