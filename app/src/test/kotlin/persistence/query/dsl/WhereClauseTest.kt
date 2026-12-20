package persistence.query.dsl

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class WhereClauseTest {
    private fun assertWhere(sql: String, params: Map<String, Any>, block: WhereBuilder.() -> Unit) {
        val where = WhereClause.build(block)
        assertEquals(sql, where.toWhereSql())
        assertEquals(params, where.params)
    }

    private fun assertRejected(block: WhereBuilder.() -> Unit): String =
        assertThrows(IllegalArgumentException::class.java) { WhereClause.build(block) }.message.orEmpty()

    @Test
    fun `no criteria render nothing`() {
        val where = WhereClause.build {}
        assertEquals("", where.toWhereSql())
        assertEquals("", where.toAndSql())
        assertEquals(emptyMap<String, Any>(), where.params)
    }

    @Test
    fun `one criterion renders as WHERE and as AND`() {
        val where = WhereClause.build { eq(o.id, 7) }
        assertEquals("WHERE o.id = :__qb_0", where.toWhereSql())
        assertEquals("AND (o.id = :__qb_0)", where.toAndSql())
        assertEquals(mapOf<String, Any>("__qb_0" to 7L), where.params)
    }

    @Test
    fun `every operator renders with its own parameter`() = assertWhere(
        "WHERE o.status = :__qb_0 AND o.reference = :__qb_1 AND o.customer_id <> :__qb_2 AND o.id > :__qb_3 " +
            "AND o.id >= :__qb_4 AND o.id < :__qb_5 AND o.id <= :__qb_6 AND o.total IS NULL " +
            "AND o.created_at IS NOT NULL AND o.id IN (<__qb_7>) AND o.status NOT IN (<__qb_8>) " +
            "AND o.reference LIKE :__qb_9 ESCAPE CHR(92) AND c.name LIKE :__qb_10 ESCAPE CHR(92)",
        mapOf(
            "__qb_0" to "NEW", "__qb_1" to "R1", "__qb_2" to 2L, "__qb_3" to 3L, "__qb_4" to 4L, "__qb_5" to 5L,
            "__qb_6" to 6L, "__qb_7" to listOf(7L, 8L), "__qb_8" to listOf("PAID"), "__qb_9" to "A%",
            "__qb_10" to "%B%",
        ),
    ) {
        eq(o.status, Status.NEW)
        eqIfNotBlank(o.reference, "R1")
        ne(o.customerId, 2)
        gt(o.id, 3)
        gte(o.id, 4)
        lt(o.id, 5)
        lte(o.id, 6)
        isNull(o.total)
        isNotNull(o.createdAt)
        inList(o.id, listOf(7, 8))
        notInList(o.status, listOf(Status.PAID))
        likePrefix(o.reference, "A")
        likeContains(c.name, "B")
    }

    @Test
    fun `null skips every operator`() = assertWhere("", emptyMap()) {
        eq(o.id, null)
        eqIfNotBlank(o.reference, null)
        ne(o.id, null)
        gt(o.id, null)
        gte(o.id, null)
        lt(o.id, null)
        lte(o.id, null)
        inList(o.id, null)
        notInList(o.id, null)
        likePrefix(o.reference, null)
        likeContains(o.reference, null)
        ifNotNull(null as String?) { "never" }
        ifTrue(false) { "never" }
    }

    @Test
    fun `blank form input skips the tolerant operators`() = assertWhere("", emptyMap()) {
        eqIfNotBlank(o.reference, "")
        eqIfNotBlank(c.name, "  ")
        likePrefix(o.reference, " ")
        likeContains(o.reference, "")
    }

    @Test
    fun `an empty string is rejected with advice wherever a value is bound`() {
        val message = assertRejected { eq(o.reference, "") }
        listOf("o.reference", "normalize", "null", "eqIfNotBlank", "isNull")
            .forEach { assertTrue(it in message, message) }
        assertRejected { ne(o.reference, "") }
        assertRejected { gte(o.reference, "") }
        assertRejected { inList(o.reference, listOf("a", "")) }
        assertRejected { notInList(o.reference, listOf("a", "")) }
        assertRejected { ifTrue(true) { "x = ${bind("")}" } }
    }

    @Test
    fun `an empty allow-list matches nothing and an empty deny-list filters nothing`() {
        assertWhere("WHERE 1 = 0", emptyMap()) { inList(o.id, emptyList()) }
        assertWhere("", emptyMap()) { notInList(o.id, emptyList()) }
    }

    @Test
    fun `900 values stay one list and 901 become two`() {
        val values = (1L..901L).toList()
        assertWhere("WHERE o.id IN (<__qb_0>)", mapOf("__qb_0" to (1L..900L).toList())) {
            inList(o.id, values.take(900))
        }
        val twoChunks = mapOf("__qb_0" to (1L..900L).toList(), "__qb_1" to listOf(901L))
        assertWhere("WHERE (o.id IN (<__qb_0>) OR o.id IN (<__qb_1>))", twoChunks) { inList(o.id, values) }
        assertWhere("WHERE (o.id NOT IN (<__qb_0>) AND o.id NOT IN (<__qb_1>))", twoChunks) { notInList(o.id, values) }
    }

    @Test
    fun `duplicates are dropped before chunking`() = assertWhere(
        "WHERE (o.id IN (<__qb_0>) OR o.id IN (<__qb_1>))",
        mapOf("__qb_0" to listOf(1L, 2L), "__qb_1" to listOf(3L)),
    ) { inList(o.id, listOf(1, 1, 2, 3, 2), chunkSize = 2) }

    @ParameterizedTest
    @ValueSource(ints = [0, 1001])
    fun `a chunk size Oracle cannot take is rejected`(size: Int) {
        assertRejected { inList(o.id, listOf(1), chunkSize = size) }
    }

    @Test
    fun `LIKE wildcards in the input are escaped`() = assertWhere(
        "WHERE o.reference LIKE :__qb_0 ESCAPE CHR(92) AND c.name LIKE :__qb_1 ESCAPE CHR(92)",
        mapOf("__qb_0" to """50\%\_a\\b%""", "__qb_1" to """%50\%\_a\\b%"""),
    ) {
        likePrefix(o.reference, """50%_a\b""")
        likeContains(c.name, """50%_a\b""")
    }

    @Test
    fun `a second eq on a column in one AND group is rejected`() {
        assertRejected {
            eq(o.id, 1)
            eq(o.id, 2)
        }
        assertRejected {
            eq(o.reference, "a")
            eqIfNotBlank(o.reference, "b")
        }
        assertRejected {
            or {
                and {
                    eq(o.id, 1)
                    eq(o.id, 2)
                }
            }
        }
        // Reported whatever the data, not only once both values happen to be set.
        assertRejected {
            eq(o.id, null)
            eq(o.id, 2)
        }
    }

    @Test
    fun `ranges, other aliases and OR groups may repeat a column`() {
        val other = OrdersTable.asAlias("o2")
        assertWhere(
            "WHERE o.id = :__qb_0 AND o2.id = :__qb_1 AND o.customer_id >= :__qb_2 AND o.customer_id <= :__qb_3 " +
                "AND (o.status = :__qb_4 OR o.status = :__qb_5)",
            mapOf(
                "__qb_0" to 1L, "__qb_1" to 2L, "__qb_2" to 10L, "__qb_3" to 20L, "__qb_4" to "NEW", "__qb_5" to "PAID",
            ),
        ) {
            eq(o.id, 1)
            eq(other.id, 2)
            gte(o.customerId, 10)
            lte(o.customerId, 20)
            or {
                eq(o.status, Status.NEW)
                eq(o.status, Status.PAID)
            }
        }
    }

    @Test
    fun `nested groups keep their parentheses and empty ones disappear`() {
        assertWhere(
            "WHERE o.id = :__qb_0 AND (o.status = :__qb_1 OR (o.status = :__qb_2 AND o.reference IS NULL))",
            mapOf("__qb_0" to 1L, "__qb_1" to "NEW", "__qb_2" to "PAID"),
        ) {
            eq(o.id, 1)
            or {
                eq(o.status, Status.NEW)
                and {
                    eq(o.status, Status.PAID)
                    isNull(o.reference)
                }
            }
            and { }
            or { and { eq(o.customerId, null) } }
        }
        assertWhere("", emptyMap()) { or { and { } } }
    }

    @Test
    fun `a raw predicate is isolated by parentheses and can reuse one placeholder`() = assertWhere(
        "WHERE o.id = :__qb_0 AND (o.total < :__qb_1 OR (o.total = :__qb_1 AND o.id < :__qb_2)) AND (1 = 1 OR 2 = 2)",
        mapOf("__qb_0" to 1L, "__qb_1" to 5L, "__qb_2" to 9L),
    ) {
        eq(o.id, 1)
        ifNotNull(5L to 9L) { (total, id) ->
            val p = bind(total)
            "${o.total} < $p OR (${o.total} = $p AND ${o.id} < ${bind(id)})"
        }
        ifTrue(true) { "1 = 1 OR 2 = 2" }
    }

    @Test
    fun `a raw predicate binds a value the way its column stores it`() =
        assertWhere("WHERE (o.status = :__qb_0)", mapOf("__qb_0" to "PAID")) {
            ifNotNull(Status.PAID) { "${o.status} = ${bind(o.status, it)}" }
        }

    @Test
    fun `LIKE searches for what the column stores`() {
        val upper = BoundColumn("t", Column<String>("t", "code") { it.uppercase() })
        assertWhere("WHERE t.code LIKE :__qb_0 ESCAPE CHR(92)", mapOf("__qb_0" to "AB%")) { likePrefix(upper, "ab") }
    }

    @Test
    fun `a literal that JDBI would misread is rejected with advice`() {
        val message = assertRejected { ifTrue(true) { "o.reference LIKE 'a' ESCAPE '\\'" } }
        assertTrue("CHR(92)" in message, message)
    }

    @Test
    fun `a blank raw predicate and a bound collection are rejected`() {
        assertRejected { ifTrue(true) { " " } }
        assertRejected { ifTrue(true) { "x = ${bind(listOf(1, 2))}" } }
    }

    @Test
    fun `a column serializes its own values`() {
        val code = BoundColumn("t", Column<Status>("t", "code") { it.ordinal })
        val params = mapOf("__qb_0" to 1, "__qb_1" to listOf(0))
        assertWhere("WHERE t.code = :__qb_0 AND t.code NOT IN (<__qb_1>)", params) {
            eq(code, Status.PAID)
            notInList(code, listOf(Status.NEW))
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "1a", "a b", "a;b", "a-b", "a'", "o\n", "é"])
    fun `an invalid identifier is rejected everywhere`(name: String) {
        listOf<() -> Any>(
            { Column<Long>(name, "id") },
            { Column<Long>("orders", name) },
            { BoundColumn(name, o.id.column) },
            { OrdersTable.asAlias(name) },
            { object : TableAlias(name, "o") {} },
        ).forEach { assertThrows(IllegalArgumentException::class.java) { it() } }
    }

    @Test
    fun `a valid identifier is accepted`() {
        assertEquals("_o1.id", OrdersTable.asAlias("_o1").id.qualifiedName)
        assertEquals("app.orders", Column<Long>("app.orders", "id").table)
    }

    @Test
    fun `bindTo binds every value next to hand-written parameters`() = withoutDatabase { handle ->
        val where = WhereClause.build {
            eq(o.id, 1)
            inList(o.status, listOf(Status.NEW, Status.PAID))
        }
        val statement = handle.createUpdate("DELETE FROM orders o WHERE o.total = :total ${where.toAndSql()}")
        where.bindTo(statement.bind("total", 1))
        assertEquals(setOf("total", "__qb_0", "____qb_1_0", "____qb_1_1"), statement.boundNames())
    }

    @Test
    fun `a second clause on one statement is rejected instead of overwriting the first`() = withoutDatabase { handle ->
        val statement = handle.createQuery("SELECT 1 FROM dual")
        WhereClause.build { eq(o.id, 1) }.bindTo(statement)
        val second = WhereClause.build { eq(o.customerId, 2) }
        assertThrows(IllegalStateException::class.java) { second.bindTo(statement) }
    }
}
