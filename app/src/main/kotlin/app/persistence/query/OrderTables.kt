package app.persistence.query

import app.domain.OrderStatus
import persistence.sql.Table
import java.math.BigDecimal
import java.time.LocalDateTime

// The rows of `db/orders.sql`, one data class per table. They stay in the persistence layer: the domain's Order also
// carries its items, which no single row holds.

internal data class OrderRow(
    val id: Long,
    val customerId: Long,
    val status: OrderStatus,
    val reference: String?,
    val total: BigDecimal,
    val createdAt: LocalDateTime,
)

internal data class CustomerRow(val id: Long, val name: String, val region: String)

internal data class OrderItemRow(val orderId: Long, val lineNo: Int, val sku: String, val quantity: Int)

internal class OrdersTable(alias: String) : Table<OrderRow>("orders", alias) {
    val id = col(OrderRow::id)
    val customerId = col(OrderRow::customerId)
    val status = col(OrderRow::status)
    val reference = col(OrderRow::reference)
    val total = col(OrderRow::total)
    val createdAt = col(OrderRow::createdAt)
}

internal class CustomersTable(alias: String) : Table<CustomerRow>("customers", alias) {
    val id = col(CustomerRow::id)
    val name = col(CustomerRow::name)
    val region = col(CustomerRow::region)
}

internal class OrderItemsTable(alias: String) : Table<OrderItemRow>("order_items", alias) {
    val orderId = col(OrderItemRow::orderId)
    val lineNo = col(OrderItemRow::lineNo)
    val sku = col(OrderItemRow::sku)
    val quantity = col(OrderItemRow::quantity)
}
