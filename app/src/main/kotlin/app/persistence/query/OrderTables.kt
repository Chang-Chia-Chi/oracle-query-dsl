package app.persistence.query

import app.domain.OrderStatus
import app.persistence.query.dsl.TableAlias
import java.math.BigDecimal
import java.time.LocalDateTime

class OrdersTable private constructor(alias: String) : TableAlias("orders", alias) {
    val id = column<Long>("id")
    val customerId = column<Long>("customer_id")
    val status = column<OrderStatus>("status") { it.name }
    val reference = column<String>("reference")
    val total = column<BigDecimal>("total")
    val createdAt = column<LocalDateTime>("created_at")

    companion object {
        fun asAlias(alias: String) = OrdersTable(alias)
    }
}

class CustomersTable private constructor(alias: String) : TableAlias("customers", alias) {
    val id = column<Long>("id")
    val name = column<String>("name")
    val region = column<String>("region")

    companion object {
        fun asAlias(alias: String) = CustomersTable(alias)
    }
}

class OrderItemsTable private constructor(alias: String) : TableAlias("order_items", alias) {
    val orderId = column<Long>("order_id")
    val lineNo = column<Int>("line_no")
    val sku = column<String>("sku")
    val quantity = column<Int>("quantity")

    companion object {
        fun asAlias(alias: String) = OrderItemsTable(alias)
    }
}
