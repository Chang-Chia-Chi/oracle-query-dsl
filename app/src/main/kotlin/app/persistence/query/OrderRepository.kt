package app.persistence.query

import app.domain.Order
import app.domain.OrderCriteria
import app.domain.OrderCursor
import app.domain.OrderItem
import app.domain.OrderPage
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import persistence.sql.Query
import persistence.sql.SortKey
import persistence.sql.asc
import persistence.sql.desc
import persistence.sql.installSqlDsl
import persistence.sql.selectFrom

private val o = OrdersTable("o")
private val c = CustomersTable("c")
private val i = OrderItemsTable("i")

/** Each order ends in the primary key, so a page boundary never falls between equal rows. */
enum class OrderSearchSort(internal val keys: List<SortKey>) {
    NEWEST_FIRST(listOf(o.createdAt.desc(), o.id.desc())),
    OLDEST_FIRST(listOf(o.createdAt.asc(), o.id.asc())),
}

class OrderRepository(jdbi: Jdbi) {
    private val jdbi = jdbi.installSqlDsl()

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
            val rows = query.list(handle)
            val page = rows.take(limit)
            val items = itemsByOrder(handle, page.map { it.id })
            OrderPage(
                orders = page.map { it.toOrder(items[it.id].orEmpty()) },
                next = page.lastOrNull()?.takeIf { rows.size > limit }?.let { OrderCursor(it.createdAt, it.id) },
            )
        }
    }

    /** All orders matching [criteria], whatever page the caller is on. */
    fun count(criteria: OrderCriteria): Long {
        val query = ordersMatching(criteria)
        return jdbi.withHandle<Long, Exception> { query.count(it) }
    }

    private fun ordersMatching(
        criteria: OrderCriteria,
        sort: OrderSearchSort = OrderSearchSort.NEWEST_FIRST,
        after: OrderCursor? = null,
        fetch: Int? = null,
    ): Query<OrderRow> = selectFrom(o) {
        leftJoinIfUsed(c) { c.id eq o.customerId } // only for the customer filters
        optional { // null, and blank text, mean "do not filter on this"
            o.customerId isIn criteria.customerIds // empty: no rows
            o.status isIn criteria.statuses
            o.status notIn criteria.excludedStatuses
            o.reference eq criteria.reference
            o.reference startsWith criteria.referencePrefix
            c.region eq criteria.customerRegion
            c.name contains criteria.customerNameContains
            o.createdAt gte criteria.createdFrom
            o.createdAt lt criteria.createdBefore
            whenPresent(criteria.sku) { sku -> exists(i) { i.orderId eq o.id; i.sku eq sku } }
        }
        orderBy(sort.keys)
        seekAfter(after?.createdAt, after?.id)
        if (fetch != null) limit(fetch)
    }

    private fun itemsByOrder(handle: Handle, orderIds: List<Long>): Map<Long, List<OrderItem>> {
        if (orderIds.isEmpty()) return emptyMap()
        return selectFrom(i) {
            where { i.orderId isIn orderIds }
            orderBy(i.orderId, i.lineNo)
        }.list(handle).groupBy({ it.orderId }, { OrderItem(it.sku, it.quantity) })
    }
}

private fun OrderRow.toOrder(items: List<OrderItem>) =
    Order(id, customerId, status, reference, total, createdAt, items)
