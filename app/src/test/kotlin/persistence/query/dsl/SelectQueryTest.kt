package persistence.query.dsl

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class SelectQueryTest {
    private val full = SelectQuery.from(o, "o.id, o.total") {
        limit(21)
        orderBy(SampleSort.NEWEST)
        leftJoin(c, "c.id = o.customer_id AND c.region = ${bind("EU")}")
        where {
            eq(o.status, Status.NEW)
            inList(o.id, listOf(1, 2))
        }
    }

    @Test
    fun `the smallest query is projection and table`() {
        val query = SelectQuery.from(o, "o.id")
        assertEquals("SELECT o.id\nFROM orders o", query.toSql())
        assertEquals("SELECT COUNT(*)\nFROM orders o", query.toCountSql())
        assertEquals(emptyMap<String, Any>(), query.params)
    }

    @Test
    fun `clauses come out in SQL order whatever the order of the calls`() {
        val expected =
            """
            SELECT o.id, o.total
            FROM orders o
            LEFT JOIN customers c ON c.id = o.customer_id AND c.region = :__qb_0
            WHERE o.status = :__qb_1 AND o.id IN (<__qb_2>)
            ORDER BY o.created_at DESC, o.id DESC
            FETCH FIRST :__qb_3 ROWS ONLY
            """
        assertEquals(expected.trimIndent(), full.toSql())
        assertEquals(
            mapOf("__qb_0" to "EU", "__qb_1" to "NEW", "__qb_2" to listOf(1L, 2L), "__qb_3" to 21),
            full.params,
        )
    }

    @Test
    fun `the count keeps joins and filter and drops projection, order and limit`() {
        val expected =
            """
            SELECT COUNT(*)
            FROM orders o
            LEFT JOIN customers c ON c.id = o.customer_id AND c.region = :__qb_0
            WHERE o.status = :__qb_1 AND o.id IN (<__qb_2>)
            """
        assertEquals(expected.trimIndent(), full.toCountSql())
        assertEquals(mapOf("__qb_0" to "EU", "__qb_1" to "NEW", "__qb_2" to listOf(1L, 2L)), full.countParams)
    }

    @Test
    fun `bindTo binds the limit and bindCountTo does not`() = withoutDatabase { handle ->
        val shared = setOf("__qb_0", "__qb_1", "____qb_2_0", "____qb_2_1")
        assertEquals(shared + "__qb_3", full.bindTo(handle.createQuery(full.toSql())).boundNames())
        assertEquals(shared, full.bindCountTo(handle.createQuery(full.toCountSql())).boundNames())
    }

    @Test
    fun `joins keep their order and an identical one is added once`() {
        val previous = OrdersTable.asAlias("prev")
        val query = SelectQuery.from(o, "o.id") {
            join(previous, "prev.id = o.id - 1")
            join(c, "c.id = o.customer_id")
            join(previous, " prev.id  =\n o.id - 1 ")
        }
        assertEquals(
            "SELECT o.id\nFROM orders o\nJOIN orders prev ON prev.id = o.id - 1\n" +
                "JOIN customers c ON c.id = o.customer_id",
            query.toSql(),
        )
    }

    private fun assertConflict(block: SelectQueryBuilder.() -> Unit) {
        assertThrows(IllegalStateException::class.java) { SelectQuery.from(o, "o.id", block) }
    }

    @Test
    fun `an alias cannot stand for two different joins`() {
        assertConflict {
            join(c, "c.id = o.customer_id")
            join(c, "c.id = o.id")
        }
        assertConflict {
            join(c, "c.id = o.customer_id")
            leftJoin(c, "c.id = o.customer_id")
        }
        // White space matters inside a quoted literal.
        assertConflict {
            join(c, "c.name = 'a b'")
            join(c, "c.name = 'a  b'")
        }
        // Oracle does not tell C from c.
        assertConflict {
            join(c, "c.id = 1")
            join(OrdersTable.asAlias("C"), "c.id = 1")
        }
        assertConflict { join(CustomersTable.asAlias("o"), "o.id = o.customer_id") }
    }

    @Test
    fun `a join parameter bound once keeps a repeated join identical`() {
        val query = SelectQuery.from(o, "o.id") {
            val region = bind("EU")
            join(c, "c.region = $region")
            join(c, "c.region = $region")
        }
        assertEquals("SELECT o.id\nFROM orders o\nJOIN customers c ON c.region = :__qb_0", query.toSql())
        assertEquals(mapOf<String, Any>("__qb_0" to "EU"), query.countParams)
    }

    @Test
    fun `a line comment in a join cannot hide the filter`() {
        val query = SelectQuery.from(o, "o.id") {
            join(c, "c.id = o.customer_id -- owner")
            where { eq(o.id, 1) }
        }
        assertEquals(
            "SELECT o.id\nFROM orders o\nJOIN customers c ON c.id = o.customer_id -- owner\nWHERE o.id = :__qb_0",
            query.toSql(),
        )
    }

    @Test
    fun `repeated where blocks are one AND group`() {
        val query = SelectQuery.from(o, "o.id") {
            where { eq(o.id, 1) }
            where { isNull(o.reference) }
        }
        assertEquals("SELECT o.id\nFROM orders o\nWHERE o.id = :__qb_0 AND o.reference IS NULL", query.toSql())
        assertThrows(IllegalArgumentException::class.java) {
            SelectQuery.from(o, "o.id") {
                where { eq(o.id, 1) }
                where { eq(o.id, 2) }
            }
        }
    }

    @Test
    fun `a filter on a table that is not joined is rejected, in a nested group too`() {
        assertConflict { where { eq(c.name, "Ann") } }
        assertConflict { where { or { and { isNull(c.name) } } } }
        assertConflict { where { inList(c.name, emptyList()) } }
        val skipped = SelectQuery.from(o, "o.id") { where { eqIfNotBlank(c.name, " ") } }
        assertEquals("SELECT o.id\nFROM orders o", skipped.toSql())
        val joinedLater = SelectQuery.from(o, "o.id") {
            where { isNull(CustomersTable.asAlias("C").name) }
            join(c, "c.id = o.customer_id")
        }
        assertEquals(
            "SELECT o.id\nFROM orders o\nJOIN customers c ON c.id = o.customer_id\nWHERE C.name IS NULL",
            joinedLater.toSql(),
        )
    }

    @ParameterizedTest
    @ValueSource(ints = [0, -1, Int.MIN_VALUE])
    fun `a limit that returns nothing is rejected`(rows: Int) {
        assertThrows(IllegalArgumentException::class.java) { SelectQuery.from(o, "o.id") { limit(rows) } }
    }

    @Test
    fun `a DISTINCT projection has no count and a blank join condition no meaning`() {
        val query = SelectQuery.from(o, "DISTINCT o.status")
        assertEquals("SELECT DISTINCT o.status\nFROM orders o", query.toSql())
        assertThrows(IllegalStateException::class.java) { query.toCountSql() }
        assertThrows(IllegalArgumentException::class.java) { SelectQuery.from(o, "o.id") { join(c, " ") } }
    }
}
