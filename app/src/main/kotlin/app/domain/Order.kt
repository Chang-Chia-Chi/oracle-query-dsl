package app.domain

import java.math.BigDecimal
import java.time.LocalDateTime

enum class OrderStatus { NEW, PAID, SHIPPED, CANCELLED }

data class OrderItem(val sku: String, val quantity: Int)

data class Order(
    val id: Long,
    val customerId: Long,
    val status: OrderStatus,
    val reference: String?,
    val total: BigDecimal,
    val createdAt: LocalDateTime,
    val items: List<OrderItem>,
)

/** Every `null` means "do not filter on this". */
data class OrderCriteria(
    /** The customers the caller may see. Empty means none, not all. */
    val customerIds: Set<Long>? = null,
    val statuses: Set<OrderStatus>? = null,
    val excludedStatuses: Set<OrderStatus>? = null,
    val reference: String? = null,
    val referencePrefix: String? = null,
    val customerRegion: String? = null,
    val customerNameContains: String? = null,
    val createdFrom: LocalDateTime? = null,
    val createdBefore: LocalDateTime? = null,
    val sku: String? = null,
)

/** The last order of a page; the next page starts right after it. */
data class OrderCursor(val createdAt: LocalDateTime, val id: Long)

data class OrderPage(val orders: List<Order>, val next: OrderCursor?)
