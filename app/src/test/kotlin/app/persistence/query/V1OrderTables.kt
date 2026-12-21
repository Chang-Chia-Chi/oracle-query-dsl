package app.persistence.query

// The v1 tables of `db/orders.sql`, for the v1 DSL's own Oracle test; OrderRepository reads through v2.

import app.domain.OrderStatus
import persistence.query.dsl.TableAlias
import java.math.BigDecimal
import java.time.LocalDateTime

class V1OrdersTable private constructor(alias: String) : TableAlias("orders", alias) {
    val id = column<Long>("id")
    val customerId = column<Long>("customer_id")
    val status = column<OrderStatus>("status") { it.name }
    val reference = column<String>("reference")
    val total = column<BigDecimal>("total")
    val createdAt = column<LocalDateTime>("created_at")

    companion object {
        fun asAlias(alias: String) = V1OrdersTable(alias)
    }
}

class V1CustomersTable private constructor(alias: String) : TableAlias("customers", alias) {
    val id = column<Long>("id")
    val name = column<String>("name")
    val region = column<String>("region")

    companion object {
        fun asAlias(alias: String) = V1CustomersTable(alias)
    }
}
