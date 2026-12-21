package persistence.sql

import money.Money
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

data class OrderWithCustomer(val id: Long, val reference: String, val name: String, val region: String?)

data class RegionTotal(val region: String?, val orders: Long, val total: Money)

class SelectTest {
    private val at = LocalDateTime.of(2026, 1, 2, 3, 4, 5)

    @Test
    fun `selectFrom reads every column of the row class, renamed ones included`() {
        val query = selectFrom(o)
        assertEquals(
            "SELECT o.id, o.customer_id, o.status, o.ref, o.total, o.created_at, o.note\nFROM sql_orders o",
            query.toSql(),
        )
        assertEquals("SELECT COUNT(*)\nFROM sql_orders o", query.toCountSql())
        assertEquals(emptyMap<String, Any?>(), query.params)
    }

    @Test
    fun `clauses come out in SQL order whatever the order of the calls`() {
        val query = selectFrom(o) {
            limit(21)
            orderBy(o.createdAt.desc(), o.id.desc())
            optional { o.reference startsWith "A-" }
            join(c) { c.id eq o.customerId }
            where { o.tenantId eq 7L }
        }
        val expected =
            """
            SELECT o.id, o.customer_id, o.status, o.ref, o.total, o.created_at, o.note
            FROM sql_orders o
            JOIN sql_customers c ON c.id = o.customer_id
            WHERE o.tenant_id = :__qb_1 AND o.ref LIKE :__qb_0 ESCAPE CHR(92)
            ORDER BY o.created_at DESC, o.id DESC
            FETCH FIRST :__qb_2 ROWS ONLY
            """
        assertEquals(expected.trimIndent(), query.toSql())
        assertEquals(mapOf("__qb_0" to "A-%", "__qb_1" to 7L, "__qb_2" to 21), query.params)
        assertEquals(
            """
            SELECT COUNT(*)
            FROM sql_orders o
            JOIN sql_customers c ON c.id = o.customer_id
            WHERE o.tenant_id = :__qb_1 AND o.ref LIKE :__qb_0 ESCAPE CHR(92)
            """.trimIndent(),
            query.toCountSql(),
        )
        assertEquals(mapOf("__qb_0" to "A-%", "__qb_1" to 7L), query.countParams)
    }

    @Test
    fun `selectInto matches by property name and renames with AS where the names differ`() {
        val query = selectInto<OrderWithCustomer>(o.id, o.reference, c.name, c.region).from(o) {
            join(c) { c.id eq o.customerId }
        }
        assertEquals(
            "SELECT o.id, o.ref AS \"reference\", c.name, c.region\nFROM sql_orders o\n" +
                "JOIN sql_customers c ON c.id = o.customer_id",
            query.toSql(),
        )
    }

    @Test
    fun `a projection that cannot fill the target class is refused when the query is built`() {
        val missing = assertThrows(IllegalArgumentException::class.java) {
            selectInto<OrderWithCustomer>(o.id, o.reference, c.name).from(o) { join(c) { c.id eq o.customerId } }
        }
        assertEquals("OrderWithCustomer needs [region], which the projection does not select", missing.message)
        val twice = assertThrows(IllegalArgumentException::class.java) {
            selectInto<OrderWithCustomer>(o.id, c.id, o.reference, c.name, c.region).from(o) {
                join(c) { c.id eq o.customerId }
            }
        }
        assertEquals("OrderWithCustomer.[id] would be filled twice", twice.message)
        val unknown = assertThrows(IllegalArgumentException::class.java) {
            selectInto<OrderWithCustomer>(o.id, o.reference, c.name, c.region, o.total).from(o) {
                join(c) { c.id eq o.customerId }
            }
        }
        assertEquals(
            "OrderWithCustomer has no property for o.total: use .into(OrderWithCustomer::...)",
            unknown.message,
        )
    }

    @Test
    fun `aggregates go through into, group by and having, and the count wraps the grouped query`() {
        val items = arrayOf(c.region, count().into(RegionTotal::orders), sum(o.total).into(RegionTotal::total))
        val query = selectInto<RegionTotal>(*items)
            .from(o) {
                join(c) { c.id eq o.customerId }
                where { o.status ne Status.NEW }
                groupBy(c.region)
                having { count() gt 1L }
                orderBy(sum(o.total).desc())
            }
        val expected =
            """
            SELECT c.region, COUNT(*) AS "orders", SUM(o.total) AS "total"
            FROM sql_orders o
            JOIN sql_customers c ON c.id = o.customer_id
            WHERE o.status <> :__qb_0
            GROUP BY c.region
            HAVING COUNT(*) > :__qb_1
            ORDER BY SUM(o.total) DESC
            """
        assertEquals(expected.trimIndent(), query.toSql())
        val count =
            """
            SELECT COUNT(*) FROM (
            SELECT 1
            FROM sql_orders o
            JOIN sql_customers c ON c.id = o.customer_id
            WHERE o.status <> :__qb_0
            GROUP BY c.region
            HAVING COUNT(*) > :__qb_1
            )
            """
        assertEquals(count.trimIndent(), query.toCountSql())
    }

    @Test
    fun `an aggregate in where, and having without groupBy, are refused`() {
        val inWhere = assertThrows(IllegalArgumentException::class.java) {
            selectFrom(o) { where { count() gt 1L } }
        }
        assertEquals("The aggregate COUNT(*) is not allowed in where { }: use having { }", inWhere.message)
        assertThrows(IllegalStateException::class.java) { selectFrom(o) { having { count() gt 1L } } }
    }

    @Test
    fun `distinct is counted in a subquery`() {
        val query = selectInto<Customer>(c.id, c.name, c.region).from(c) { distinct() }
        assertEquals("SELECT DISTINCT c.id, c.name, c.region\nFROM sql_customers c", query.toSql())
        assertEquals(
            "SELECT COUNT(*) FROM (\nSELECT DISTINCT c.id, c.name, c.region\nFROM sql_customers c\n)",
            query.toCountSql(),
        )
    }

    @Test
    fun `leftJoinIfUsed is written only when something reads the table, in a filter, the projection or a join`() {
        val unused = selectFrom(o) { leftJoinIfUsed(c) { c.id eq o.customerId } }
        assertEquals(selectFrom(o).toSql(), unused.toSql())

        val filtered = selectFrom(o) {
            leftJoinIfUsed(c) { c.id eq o.customerId }
            optional { c.region eq "EU" }
        }
        assertEquals(
            "SELECT o.id, o.customer_id, o.status, o.ref, o.total, o.created_at, o.note\nFROM sql_orders o\n" +
                "LEFT JOIN sql_customers c ON c.id = o.customer_id\nWHERE c.region = :__qb_0",
            filtered.toSql(),
        )
        val skipped = selectFrom(o) {
            leftJoinIfUsed(c) { c.id eq o.customerId }
            optional { c.region eq null }
        }
        assertEquals(selectFrom(o).toSql(), skipped.toSql())

        // i is needed by the projection; c only by the join condition of i.
        val i2 = ItemsTable("i2")
        val chained = selectInto<Item>(i2.orderId, i2.lineNo, i2.sku, i2.quantity).from(o) {
            leftJoinIfUsed(c) { c.id eq o.customerId }
            leftJoinIfUsed(i2) { i2.orderId eq o.id; i2.sku eq c.name }
        }
        assertEquals(
            "SELECT i2.order_id, i2.line_no, i2.sku, i2.quantity\nFROM sql_orders o\n" +
                "LEFT JOIN sql_customers c ON c.id = o.customer_id\n" +
                "LEFT JOIN sql_items i2 ON i2.order_id = o.id AND i2.sku = c.name",
            chained.toSql(),
        )
    }

    @Test
    fun `a value bound in a join condition that is left out is not bound`() {
        val query = selectFrom(o) {
            leftJoinIfUsed(c) { c.id eq o.customerId; c.region eq "EU" }
            where { o.id eq 1L }
        }
        assertEquals(mapOf("__qb_0" to 1L), query.params)
    }

    @Test
    fun `reading a table the query does not join, or joining an alias twice, is refused`() {
        val notJoined = assertThrows(IllegalStateException::class.java) {
            selectFrom(o) { where { c.region eq "EU" } }
        }
        assertEquals("The query reads [c], which it does not join", notJoined.message)
        assertThrows(IllegalStateException::class.java) { selectFrom(o) { orderBy(c.name) } }
        assertThrows(IllegalArgumentException::class.java) {
            selectFrom(o) {
                join(c) { c.id eq o.customerId }
                leftJoin(c) { c.id eq o.customerId }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { selectFrom(o) { join(OrdersTable("O")) { o.id eq o.id } } }
    }

    @Test
    fun `seekAfter writes a range Oracle can seek to, then the exact boundary, and only on the page`() {
        val query = selectFrom(o) {
            where { o.tenantId eq 7L }
            orderBy(o.createdAt.desc(), o.id.desc())
            seekAfter(at, 42L)
            limit(10)
        }
        val expected =
            """
            SELECT o.id, o.customer_id, o.status, o.ref, o.total, o.created_at, o.note
            FROM sql_orders o
            WHERE o.tenant_id = :__qb_0 AND o.created_at <= :__qb_1 AND ((o.created_at < :__qb_1) OR (o.created_at = :__qb_1 AND o.id < :__qb_2))
            ORDER BY o.created_at DESC, o.id DESC
            FETCH FIRST :__qb_3 ROWS ONLY
            """
        assertEquals(expected.trimIndent(), query.toSql())
        assertEquals("SELECT COUNT(*)\nFROM sql_orders o\nWHERE o.tenant_id = :__qb_0", query.toCountSql())
        assertEquals(mapOf("__qb_0" to 7L), query.countParams)

        val first = selectFrom(o) {
            orderBy(o.id)
            seekAfter(null)
        }
        assertEquals(selectFrom(o) { orderBy(o.id) }.toSql(), first.toSql())
        val one = selectFrom(o) {
            orderBy(o.id)
            seekAfter(5L)
        }
        assertEquals(true, one.toSql().contains("WHERE o.id > :__qb_0\n"))
    }

    @Test
    fun `seekAfter refuses what it cannot page through`() {
        assertThrows(IllegalArgumentException::class.java) {
            selectFrom(o) { orderBy(o.note, o.id); seekAfter("x", 1L) }
        }
        assertThrows(IllegalArgumentException::class.java) { selectFrom(o) { orderBy(o.id); seekAfter(1L, 2L) } }
        assertThrows(IllegalArgumentException::class.java) { selectFrom(o) { orderBy(o.id); seekAfter("1") } }
        assertThrows(IllegalArgumentException::class.java) {
            selectFrom(o) { orderBy(o.createdAt, o.id); seekAfter(at, null) }
        }
        assertThrows(IllegalStateException::class.java) { selectFrom(o) { orderBy(o.id); seekAfter(1L); offset(10) } }
    }

    @Test
    fun `offset needs an order and comes before the fetch`() {
        val query = selectFrom(o) {
            orderBy(o.id)
            offset(40)
            limit(20)
        }
        assertEquals(true, query.toSql().endsWith("ORDER BY o.id\nOFFSET :__qb_0 ROWS\nFETCH NEXT :__qb_1 ROWS ONLY"))
        assertEquals(listOf("__qb_0" to 40L, "__qb_1" to 20), query.params.toList())
        assertThrows(IllegalStateException::class.java) { selectFrom(o) { offset(40) } }
        assertThrows(IllegalArgumentException::class.java) { selectFrom(o) { limit(0) } }
    }

    @Test
    fun `sort fields come from an allowlist and end in the tie breaker`() {
        val fields = sortFields("created" to o.createdAt, "reference" to o.reference, tieBreaker = o.id)
        assertEquals(
            "ORDER BY o.ref, o.created_at DESC, o.id",
            selectFrom(o) { orderBy(fields.parse("reference,-created")) }.toSql().lines().last(),
        )
        assertEquals(
            "ORDER BY o.created_at DESC, o.id",
            selectFrom(o) { orderBy(fields.parse(" ", default = listOf(o.createdAt.desc()))) }.toSql().lines().last(),
        )
        val unknown = assertThrows(IllegalArgumentException::class.java) { fields.parse("total") }
        assertEquals("Unknown sort field 'total'; known: created, reference", unknown.message)
        assertThrows(IllegalArgumentException::class.java) { fields.parse("created,-created") }
        assertEquals(
            "ORDER BY o.created_at NULLS LAST",
            selectFrom(o) { orderBy(o.createdAt.asc().nullsLast()) }.toSql().lines().last(),
        )
    }

    @Test
    fun `a line comment in raw SQL cannot hide the clauses after it`() {
        val query = selectFrom(o) {
            where { raw("o.id > 0 -- positive") }
            orderBy(o.id)
        }
        assertEquals(
            "WHERE (o.id > 0 -- positive\n)\nORDER BY o.id",
            query.toSql().lines().takeLast(3).joinToString("\n"),
        )
    }
}
