package app.persistence.query

import app.domain.OrderStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import persistence.query.dsl.BoundColumn
import persistence.query.dsl.Column
import persistence.query.dsl.OrderSort
import persistence.query.dsl.SelectQuery
import persistence.query.dsl.WhereBuilder
import persistence.query.dsl.WhereClause

/** What the repository does not use: the other operators, and the DSL inside hand-written SQL. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DslOnOracleTest {
    private val jdbi = OracleDb.jdbi
    private val o = V1OrdersTable.asAlias("o")
    private val c = V1CustomersTable.asAlias("c")
    private val long = Long::class.javaObjectType

    private enum class Sort(override val orderBySql: String) : OrderSort { BY_ID("o.id") }

    @BeforeAll
    fun fill() {
        OrdersSchema.recreate(jdbi)
        jdbi.useHandle<Exception> { h ->
            OrdersSchema.customer(h, 1, "Ann", "EU")
            OrdersSchema.customer(h, 2, "Bob", "US")
            OrdersSchema.order(h, 1, 1, OrderStatus.NEW, "a%b")
            OrdersSchema.order(h, 2, 1, OrderStatus.PAID, "a_b")
            OrdersSchema.order(h, 3, 2, OrderStatus.SHIPPED, null)
        }
    }

    private fun assertFinds(vararg ids: Long, filter: WhereBuilder.() -> Unit) {
        val query = SelectQuery.from(o, "o.id") {
            where(filter)
            orderBy(Sort.BY_ID)
        }
        val found = jdbi.withHandle<List<Long>, Exception> { h ->
            query.bindTo(h.createQuery(query.toSql())).mapTo(long).list()
        }
        assertEquals(ids.toList(), found)
    }

    @Test
    fun `comparison operators`() {
        assertFinds(2) { eq(o.status, OrderStatus.PAID) }
        assertFinds(1, 3) { ne(o.status, OrderStatus.PAID) }
        assertFinds(3) { gt(o.id, 2) }
        assertFinds(2, 3) { gte(o.id, 2) }
        assertFinds(1) { lt(o.id, 2) }
        assertFinds(1, 2) { lte(o.id, 2) }
        assertFinds(3) { isNull(o.reference) }
        assertFinds(1, 2) { isNotNull(o.reference) }
    }

    @Test
    fun `lists in one chunk and in many`() {
        assertFinds(1, 3) { inList(o.id, listOf(1, 3, 1), chunkSize = 1) }
        assertFinds(2) { notInList(o.id, listOf(1, 3), chunkSize = 1) }
        assertFinds { inList(o.id, emptyList()) }
        assertFinds(3) { notInList(o.id, (4L..5000L).toList() + listOf(1L, 2L)) }
    }

    /** With the literal `'\'` JDBI would lose the parameters between two LIKE filters. */
    @Test
    fun `several LIKE filters, followed by parameters and quoted text`() {
        assertFinds(1) {
            likePrefix(o.reference, "a%")
            likeContains(o.reference, "%")
            inList(o.id, listOf(1, 2, 3))
            ifTrue(true) { "o.status = 'NEW'" }
        }
        assertFinds(1, 2) {
            or {
                likePrefix(o.reference, "a%")
                likeContains(o.reference, "_")
            }
        }
        assertFinds(2) {
            ifTrue(true) { "o.reference LIKE ${bind("a\\_b")} ESCAPE CHR(92) AND o.status = 'PAID'" }
            eq(o.id, 2)
        }
    }

    @Test
    fun `a join with a parameter, its count, and a count without any parameter`() {
        val joined = SelectQuery.from(o, "o.id") {
            join(c, "c.id = o.customer_id AND c.region = ${bind("EU")} -- region")
            limit(1)
        }
        val all = SelectQuery.from(o, "o.id") { limit(1) }
        jdbi.useHandle<Exception> { h ->
            assertEquals(1, joined.bindTo(h.createQuery(joined.toSql())).mapTo(long).list().size)
            assertEquals(2L, joined.bindCountTo(h.createQuery(joined.toCountSql())).mapTo(long).one())
            assertEquals(3L, all.bindCountTo(h.createQuery(all.toCountSql())).mapTo(long).one())
        }
    }

    @Test
    fun `a filter inside hand-written SQL with its own parameter`() {
        val filter = WhereClause.build {
            likeContains(o.reference, "_")
            notInList(o.status, listOf(OrderStatus.NEW))
        }
        val found = jdbi.withHandle<List<Long>, Exception> { h ->
            val query = h.createQuery(
                "SELECT o.id FROM orders o WHERE o.customer_id = :customer ${filter.toAndSql()} FOR UPDATE SKIP LOCKED",
            )
            filter.bindTo(query.bind("customer", 1)).mapTo(long).list()
        }
        assertEquals(listOf(2L), found)
    }

    /** Oracle pads CHAR and does not pad a bound VARCHAR2, so the column has to convert its values. */
    @Test
    fun `a CHAR column needs padded values`() = jdbi.useHandle<Exception> { h ->
        h.execute("DROP TABLE IF EXISTS dsl_char PURGE")
        h.execute("CREATE TABLE dsl_char (code CHAR(5))")
        h.execute("INSERT INTO dsl_char (code) VALUES ('AB')")
        fun count(code: BoundColumn<String>): Long {
            val filter = WhereClause.build { eq(code, "AB") }
            val query = h.createQuery("SELECT COUNT(*) FROM dsl_char t ${filter.toWhereSql()}")
            return filter.bindTo(query).mapTo(long).one()
        }
        assertEquals(0L, count(BoundColumn("t", Column("dsl_char", "code"))))
        assertEquals(1L, count(BoundColumn("t", Column("dsl_char", "code") { it.padEnd(5) })))
    }

    @Test
    fun `wildcards, backslashes and other escape characters are searched literally`() = jdbi.useHandle<Exception> { h ->
        h.execute("DROP TABLE IF EXISTS dsl_like PURGE")
        h.execute("CREATE TABLE dsl_like (id NUMBER(9), v VARCHAR2(20))")
        listOf("a%b", "a_b", "a\\b", "a!b", "axb", "a\\%b", null).forEachIndexed { index, text ->
            h.createUpdate("INSERT INTO dsl_like (id, v) VALUES (:id, :v)")
                .bind("id", index + 1).bindByType("v", text, String::class.java).execute()
        }
        val v = BoundColumn("t", Column<String>("dsl_like", "v"))
        val expected = mapOf(
            "a%" to listOf(1L), "a_" to listOf(2L), "a\\" to listOf(3L, 6L), "a!" to listOf(4L), "a\\%" to listOf(6L),
            "a" to listOf(1L, 2L, 3L, 4L, 5L, 6L), "A" to emptyList(),
        )
        expected.forEach { (text, ids) ->
            val filter = WhereClause.build { likePrefix(v, text) }
            val query = h.createQuery("SELECT t.id FROM dsl_like t ${filter.toWhereSql()} ORDER BY t.id")
            assertEquals(ids, filter.bindTo(query).mapTo(long).list(), text)
        }
    }
}
