package persistence.sql

import money.Money
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ConditionsTest {
    private fun where(block: SqlFilter.Builder.() -> Unit) = SqlFilter.build(block)

    @Test
    fun `every required operator`() {
        val filter = where {
            where {
                o.id eq 1L
                o.status ne Status.NEW
                o.id gt 2L
                o.id gte 3L
                o.id lt 4L
                o.id lte 5L
                o.customerId eq o.id
                o.total.between(Money.of("1"), Money.of("2"))
                o.id isIn listOf(6L, 6L, 7L)
                o.customerId notIn listOf(8L)
                o.note.isNull()
                o.reference.isNotNull()
                o.reference startsWith "a"
                o.reference contains "b"
                o.reference endsWith "c"
                o.reference containsIgnoreCase "d"
            }
        }
        val expected = "WHERE o.id = :__qb_0 AND o.status <> :__qb_1 AND o.id > :__qb_2 AND o.id >= :__qb_3 " +
            "AND o.id < :__qb_4 AND o.id <= :__qb_5 AND o.customer_id = o.id " +
            "AND o.total BETWEEN :__qb_6 AND :__qb_7 AND o.id IN (:__qb_8, :__qb_9) " +
            "AND o.customer_id NOT IN (:__qb_10) " +
            "AND o.note IS NULL AND o.ref IS NOT NULL AND o.ref LIKE :__qb_11 ESCAPE CHR(92) " +
            "AND o.ref LIKE :__qb_12 ESCAPE CHR(92) AND o.ref LIKE :__qb_13 ESCAPE CHR(92) " +
            "AND UPPER(o.ref) LIKE UPPER(:__qb_14) ESCAPE CHR(92)"
        assertEquals(expected, filter.toWhereSql())
        assertEquals(
            listOf(1L, Status.NEW, 2L, 3L, 4L, 5L, Money.of("1"), Money.of("2"), 6L, 7L, 8L, "a%", "%b%", "%c", "%d%"),
            filter.params.values.toList(),
        )
    }

    @Test
    fun `optional conditions leave out null and blank values, and keep the rest`() {
        val nothing = where {
            optional {
                o.id eq null
                o.reference eq "  "
                o.id gt null
                o.total.between(null, null)
                o.id isIn null
                o.id notIn null
                o.reference contains ""
                or { o.id eq null; o.id lt null }
                not { o.note eq null }
                whenPresent(null as String?) { o.reference eq it }
                whenPresent(" ") { o.reference eq it }
                whenTrue(false) { o.note.isNull() }
            }
        }
        assertEquals("", nothing.toWhereSql())
        assertEquals("", nothing.toAndSql())

        val some = where {
            optional {
                o.id eq 1L
                o.total.between(Money.of("5"), null)
                o.total.between(null, Money.of("9"))
                o.id notIn emptyList()
                or { o.reference startsWith "x"; o.note contains null }
                not { o.status eq Status.NEW }
                whenPresent("SKU") { sku -> exists(i) { i.orderId eq o.id; i.sku eq sku } }
            }
        }
        assertEquals(
            "WHERE o.id = :__qb_0 AND o.total >= :__qb_1 AND o.total <= :__qb_2 " +
                "AND (o.ref LIKE :__qb_3 ESCAPE CHR(92)) " +
                "AND NOT (o.status = :__qb_4) " +
                "AND (EXISTS (SELECT 1 FROM sql_items i WHERE i.order_id = o.id AND i.sku = :__qb_5))",
            some.toWhereSql(),
        )
    }

    @Test
    fun `an empty IN matches no row, also when optional, and an empty NOT IN filters nothing`() {
        assertEquals("WHERE 1 = 0", where { where { o.id isIn emptyList() } }.toWhereSql())
        assertEquals("WHERE 1 = 0", where { optional { o.id isIn emptyList() } }.toWhereSql())
        assertEquals("", where { where { o.id notIn emptyList() } }.toWhereSql())
    }

    @Test
    fun `long lists are split at 1000 values`() {
        val filter = where { where { o.id isIn (1L..2001L).toList() } }
        val sql = filter.toWhereSql()
        assertEquals(3, Regex("o.id IN \\(").findAll(sql).count())
        assertEquals(true, sql.startsWith("WHERE (o.id IN (:__qb_0, "))
        assertEquals(true, sql.contains(":__qb_999) OR o.id IN (:__qb_1000, "))
        assertEquals(2001, filter.params.size)
        val not = where { where { o.id notIn (1L..1001L).toList() } }.toWhereSql()
        assertEquals(true, not.contains(":__qb_999) AND o.id NOT IN (:__qb_1000)"))
    }

    @Test
    fun `LIKE treats percent, underscore and backslash as ordinary characters`() {
        val filter = where { where { o.reference contains """50%_a\b""" } }
        assertEquals("""%50\%\_a\\b%""", filter.params.values.single())
    }

    @Test
    fun `an empty string, a blank pattern and a second eq on one column are refused`() {
        val empty = assertThrows(IllegalArgumentException::class.java) { where { where { o.reference eq "" } } }
        assertEquals(true, empty.message!!.startsWith("\"\" given for o.ref. Oracle stores it as NULL"))
        assertThrows(IllegalArgumentException::class.java) { where { where { o.reference contains " " } } }
        assertThrows(IllegalArgumentException::class.java) { where { where { o.id eq 1L; o.id eq 2L } } }
        assertThrows(IllegalArgumentException::class.java) { where { optional { o.id eq 1L; o.id eq null } } }
        // In an OR group the same column twice is the point.
        assertEquals(
            "WHERE (o.id = :__qb_0 OR o.id = :__qb_1)",
            where { where { or { o.id eq 1L; o.id eq 2L } } }.toWhereSql(),
        )
    }

    @Test
    fun `raw predicates are fenced, bound values reused, and a backslash before a quote refused`() {
        val filter = where {
            where {
                val id = bind(5L)
                raw("o.id < $id OR o.customer_id = $id")
                raw("o.total > ${bind(o.total, Money.of("3"))}")
            }
        }
        assertEquals("WHERE (o.id < :__qb_0 OR o.customer_id = :__qb_0) AND (o.total > :__qb_1)", filter.toWhereSql())
        assertThrows(IllegalArgumentException::class.java) { where { where { raw("o.ref LIKE 'a\\' ") } } }
        assertThrows(IllegalArgumentException::class.java) { where { where { raw(" ") } } }
    }

    @Test
    fun `exists reaches another table without joining it, and its own alias stays inside`() {
        val query = selectFrom(o) {
            where {
                exists(i) { i.orderId eq o.id; i.quantity gt 2 }
                notExists(i) { i.orderId eq o.id; i.sku eq "X" }
            }
        }
        assertEquals(
            "WHERE EXISTS (SELECT 1 FROM sql_items i WHERE i.order_id = o.id AND i.quantity > :__qb_0) " +
                "AND NOT EXISTS (SELECT 1 FROM sql_items i WHERE i.order_id = o.id AND i.sku = :__qb_1)",
            query.toSql().lines().last(),
        )
        assertThrows(IllegalStateException::class.java) {
            selectFrom(o) { where { exists(i) { i.orderId eq o.id; c.id eq o.customerId } } }
        }
    }

    @Test
    fun `one statement takes one DSL object`() = withoutDatabase { handle ->
        val filter = where { where { o.id eq 1L } }
        val statement = filter.bindTo(handle.createQuery("SELECT 1 FROM sql_orders o ${filter.toWhereSql()}"))
        assertThrows(IllegalStateException::class.java) { filter.bindTo(statement) }
    }
}
