package app.persistence.query

import app.domain.Order
import app.domain.OrderCriteria
import app.domain.OrderCursor
import app.domain.OrderItem
import app.domain.OrderStatus
import money.Money
import org.jdbi.v3.core.statement.SqlLogger
import org.jdbi.v3.core.statement.SqlStatements
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * Orders 1 to 4 are one hour apart; 5 and 6 have the time of 4.
 * Odd orders belong to customer 1 in the EU, even ones to customer 2 in the US.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrderRepositoryTest {
    private val jdbi = OracleDb.jdbi
    private val repository = OrderRepository(jdbi)
    private val counter = QueryCountLogger()
    private val start = OrdersSchema.START
    private val everything = listOf(6L, 5L, 4L, 3L, 2L, 1L)

    @BeforeAll
    fun fill() {
        OrdersSchema.recreate(jdbi)
        val last = start.plusHours(3)
        jdbi.useHandle<Exception> { h ->
            OrdersSchema.customer(h, 1, "100% Wool_Shop", "EU")
            OrdersSchema.customer(h, 2, "1000 Woolen Shops", "US")
            OrdersSchema.order(h, 1, 1, OrderStatus.NEW, "A_1", start, items("pen", "ink"))
            OrdersSchema.order(h, 2, 2, OrderStatus.PAID, "AB1", start.plusHours(1), items("pen"))
            OrdersSchema.order(h, 3, 1, OrderStatus.SHIPPED, """A\1""", start.plusHours(2))
            OrdersSchema.order(h, 4, 2, OrderStatus.CANCELLED, null, last, items("ink"))
            OrdersSchema.order(h, 5, 1, OrderStatus.NEW, "B%1", last, items("pen", "pen"))
            OrdersSchema.order(h, 6, 2, OrderStatus.PAID, "B1", last)
        }
        jdbi.getConfig(SqlStatements::class.java).sqlLogger = counter
    }

    @AfterAll
    fun detach() {
        jdbi.getConfig(SqlStatements::class.java).sqlLogger = SqlLogger.NOP_SQL_LOGGER
    }

    @BeforeEach
    fun resetCounter() = counter.statements.clear()

    private fun items(vararg skus: String) = skus.map { OrderItem(it, 2) }

    private fun assertFinds(ids: List<Long>, criteria: OrderCriteria) {
        assertEquals(ids, repository.search(criteria, limit = 100).orders.map { it.id })
        assertEquals(ids.size.toLong(), repository.count(criteria))
    }

    @Test
    fun `no criteria find everything, newest first`() = assertFinds(everything, OrderCriteria())

    @Test
    fun `an order comes back with all its columns and items`() {
        val found = repository.search(OrderCriteria(reference = "A_1"), limit = 10)
        val expected = Order(
            id = 1,
            customerId = 1,
            status = OrderStatus.NEW,
            reference = "A_1",
            total = Money.of("10.50"), // NUMBER(12,2) returns 10.5; Money compares by amount
            createdAt = start,
            items = listOf(OrderItem("pen", 2), OrderItem("ink", 2)),
        )
        assertEquals(listOf(expected), found.orders)
        assertNull(found.next)
    }

    @Test
    fun `an allow-list restricts and an empty one finds nothing`() {
        assertFinds(listOf(5, 3, 1), OrderCriteria(customerIds = setOf(1)))
        assertFinds(emptyList(), OrderCriteria(customerIds = emptySet()))
    }

    @Test
    fun `thousands of allowed customers are fine`() {
        assertFinds(listOf(6, 4, 2), OrderCriteria(customerIds = (2L..2500L).toSet()))
        assertFinds(everything, OrderCriteria(customerIds = (-2500L..2L).toSet()))
    }

    @Test
    fun `status lists include and exclude`() {
        assertFinds(listOf(6, 5, 2, 1), OrderCriteria(statuses = setOf(OrderStatus.NEW, OrderStatus.PAID)))
        assertFinds(listOf(5, 3, 1), OrderCriteria(excludedStatuses = setOf(OrderStatus.PAID, OrderStatus.CANCELLED)))
    }

    @Test
    fun `wildcards typed by a user are ordinary characters`() {
        assertFinds(listOf(1), OrderCriteria(referencePrefix = "A_"))
        assertFinds(listOf(3), OrderCriteria(referencePrefix = "A\\"))
        assertFinds(listOf(5), OrderCriteria(referencePrefix = "B%"))
        assertFinds(listOf(3, 2, 1), OrderCriteria(referencePrefix = "A"))
        assertFinds(listOf(5, 3, 1), OrderCriteria(customerNameContains = "0% Wool_"))
    }

    @Test
    fun `customer filters join the customer once and only when needed`() {
        val join = "JOIN customers c ON"
        assertFinds(listOf(5, 3, 1), OrderCriteria(customerRegion = "EU", customerNameContains = "Wool"))
        val (page, _, count) = counter.statements
        assertEquals(listOf(2, 2), listOf(page, count).map { it.split(join).size })

        counter.statements.clear()
        assertFinds(everything, OrderCriteria(customerRegion = " ", customerNameContains = ""))
        assertEquals(emptyList<String>(), counter.statements.filter { join in it })
    }

    @Test
    fun `a filter on items finds each order once`() {
        assertFinds(listOf(5, 2, 1), OrderCriteria(sku = "pen"))
        assertFinds(everything, OrderCriteria(sku = ""))
    }

    @Test
    fun `dates form a half-open range`() =
        assertFinds(listOf(3, 2), OrderCriteria(createdFrom = start.plusHours(1), createdBefore = start.plusHours(3)))

    @Test
    fun `all filters and the cursor work in one statement`() {
        val criteria = OrderCriteria(
            customerIds = (1L..2000L).toSet(),
            statuses = OrderStatus.entries.toSet(),
            excludedStatuses = setOf(OrderStatus.CANCELLED),
            reference = "A_1",
            referencePrefix = "A_",
            customerRegion = "EU",
            customerNameContains = "% Wool_",
            createdFrom = start,
            createdBefore = start.plusDays(1),
            sku = "ink",
        )
        assertFinds(listOf(1), criteria)
        val page = repository.search(criteria, limit = 1, after = OrderCursor(start.plusDays(1), 99))
        assertEquals(listOf(1L), page.orders.map { it.id })
    }

    private fun walk(sort: OrderSearchSort): List<List<Long>> {
        val first = repository.search(OrderCriteria(), limit = 2, sort = sort)
        val pages = generateSequence(first) { page ->
            page.next?.let { repository.search(OrderCriteria(), limit = 2, sort = sort, after = it) }
        }
        return pages.map { page -> page.orders.map { it.id } }.toList()
    }

    @Test
    fun `pages meet without gap or overlap even among equal times`() {
        assertEquals(listOf(listOf(6L, 5L), listOf(4L, 3L), listOf(2L, 1L)), walk(OrderSearchSort.NEWEST_FIRST))
        assertEquals(listOf(listOf(1L, 2L), listOf(3L, 4L), listOf(5L, 6L)), walk(OrderSearchSort.OLDEST_FIRST))
    }

    @Test
    fun `a page costs two statements however many orders it holds, a count one`() {
        assertEquals(6, repository.search(OrderCriteria(), limit = 100).orders.size)
        assertEquals(2, counter.statements.size)
        counter.statements.clear()
        assertEquals(6L, repository.count(OrderCriteria()))
        assertEquals(1, counter.statements.size)
    }

    @Test
    fun `the counter does see an N+1`() {
        listOf(1L, 2L, 3L).forEach { repository.count(OrderCriteria(customerIds = setOf(it))) }
        assertEquals(3, counter.statements.size)
    }
}
