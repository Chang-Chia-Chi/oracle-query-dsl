package app.persistence.query

import app.domain.Order
import app.domain.OrderCriteria
import app.domain.OrderCursor
import app.domain.OrderItem
import app.domain.OrderPage
import app.domain.OrderStatus
import app.persistence.query.dsl.OrderSort
import app.persistence.query.dsl.SelectQuery
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import java.sql.ResultSet
import java.time.LocalDateTime

private val o = OrdersTable.asAlias("o")
private val c = CustomersTable.asAlias("c")
private val i = OrderItemsTable.asAlias("i")

/** Each order ends in the primary key, so a page boundary never falls between equal rows. */
enum class OrderSearchSort(override val orderBySql: String, internal val after: String) : OrderSort {
    NEWEST_FIRST("${o.createdAt} DESC, ${o.id} DESC", "<"),
    OLDEST_FIRST("${o.createdAt}, ${o.id}", ">"),
}

class OrderRepository(private val jdbi: Jdbi) {
    /** One page of orders with their items, in two statements whatever the page size. */
    fun search(
        criteria: OrderCriteria,
        limit: Int,
        sort: OrderSearchSort = OrderSearchSort.NEWEST_FIRST,
        after: OrderCursor? = null,
    ): OrderPage {
        require(limit > 0) { "limit must be positive, not $limit" }
        // One row more than asked tells whether there is a next page.
        val query = ordersMatching(criteria, sort, after, limit + 1)
        return jdbi.withHandle<OrderPage, Exception> { handle ->
            val rows = query.bindTo(handle.createQuery(query.toSql())).map { rs, _ -> rs.toOrder() }.list()
            val page = rows.take(limit)
            val items = itemsByOrder(handle, page.map { it.id })
            OrderPage(
                orders = page.map { it.copy(items = items[it.id].orEmpty()) },
                next = page.lastOrNull()?.takeIf { rows.size > limit }?.let { OrderCursor(it.createdAt, it.id) },
            )
        }
    }

    /** All orders matching [criteria], whatever page the caller is on. */
    fun count(criteria: OrderCriteria): Long {
        val query = ordersMatching(criteria)
        return jdbi.withHandle<Long, Exception> { handle ->
            query.bindCountTo(handle.createQuery(query.toCountSql())).mapTo(Long::class.javaObjectType).one()
        }
    }

    private fun ordersMatching(
        criteria: OrderCriteria,
        sort: OrderSearchSort = OrderSearchSort.NEWEST_FIRST,
        after: OrderCursor? = null,
        fetch: Int? = null,
    ): SelectQuery {
        val columns = listOf(o.id, o.customerId, o.status, o.reference, o.total, o.createdAt)
        return SelectQuery.from(o, columns.joinToString()) {
            if (!criteria.customerRegion.isNullOrBlank() || !criteria.customerNameContains.isNullOrBlank()) {
                join(c, "${c.id} = ${o.customerId}")
            }
            where {
                inList(o.customerId, criteria.customerIds)
                inList(o.status, criteria.statuses)
                notInList(o.status, criteria.excludedStatuses)
                eqIfNotBlank(o.reference, criteria.reference)
                likePrefix(o.reference, criteria.referencePrefix)
                eqIfNotBlank(c.region, criteria.customerRegion)
                likeContains(c.name, criteria.customerNameContains)
                gte(o.createdAt, criteria.createdFrom)
                lt(o.createdAt, criteria.createdBefore)
                ifNotNull(criteria.sku?.ifBlank { null }) { sku ->
                    "EXISTS (SELECT 1 FROM $i WHERE ${i.orderId} = ${o.id} AND ${i.sku} = ${bind(sku)})"
                }
                ifNotNull(after) { cursor ->
                    val createdAt = bind(cursor.createdAt)
                    // The first condition alone is a range Oracle can seek to in the (created_at, id) index.
                    "${o.createdAt} ${sort.after}= $createdAt AND " +
                        "(${o.createdAt} ${sort.after} $createdAt OR ${o.id} ${sort.after} ${bind(cursor.id)})"
                }
            }
            orderBy(sort)
            if (fetch != null) limit(fetch)
        }
    }

    private fun itemsByOrder(handle: Handle, orderIds: List<Long>): Map<Long, List<OrderItem>> {
        if (orderIds.isEmpty()) return emptyMap()
        val query = SelectQuery.from(i, "${i.orderId}, ${i.sku}, ${i.quantity}") {
            where { inList(i.orderId, orderIds) }
            orderBy(OrderItemSort.BY_LINE)
        }
        return query.bindTo(handle.createQuery(query.toSql()))
            .map { rs, _ -> rs.getLong("order_id") to OrderItem(rs.getString("sku"), rs.getInt("quantity")) }
            .list()
            .groupBy({ it.first }, { it.second })
    }
}

private enum class OrderItemSort(override val orderBySql: String) : OrderSort {
    BY_LINE("${i.orderId}, ${i.lineNo}"),
}

private fun ResultSet.toOrder() = Order(
    id = getLong("id"),
    customerId = getLong("customer_id"),
    status = OrderStatus.valueOf(getString("status")),
    reference = getString("reference"),
    total = getBigDecimal("total"),
    createdAt = getObject("created_at", LocalDateTime::class.java),
    items = emptyList(),
)
