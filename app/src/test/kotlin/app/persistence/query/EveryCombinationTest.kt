package app.persistence.query

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import persistence.query.dsl.SelectQuery
import persistence.query.dsl.TableAlias
import persistence.query.dsl.WhereBuilder

private class Combos private constructor(alias: String) : TableAlias("dsl_combos", alias) {
    val id = column<Long>("id")
    val columns = listOf(column<String>("a"), column<String>("b"), column<String>("c"))

    companion object {
        fun asAlias(alias: String) = Combos(alias)
    }
}

private sealed interface Node

private data class Leaf(val name: String, val column: Int, val present: Boolean = true) : Node

private data class Group(val isAnd: Boolean, val children: List<Node>) : Node

/**
 * Every small filter there is, on a real Oracle. Two steps make it trustworthy without a second implementation of
 * Oracle's rules: each operator alone must find the rows written down by hand, and every combination must find
 * exactly the intersection (AND) or union (OR) of its parts. That holds for NULL as well, because the DSL has no NOT.
 *
 * The 27 rows are all combinations of hit, miss and NULL over three columns, so any two filters that mean something
 * different also find different rows.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EveryCombinationTest {
    /** One connection for all of it: opening one per query would take most of the time. */
    private val handle = OracleDb.jdbi.open()
    private val t = Combos.asAlias("t")
    private val long = Long::class.javaObjectType
    private val answers = mutableMapOf<Pair<String, Any>, Set<Long>>()

    /** Each column has its own hit, so a value bound to the wrong placeholder finds other rows. */
    private val hits = listOf("g_a", "h_b", "i_c")

    /** Rows of column `a`: 1 to 9 hold the hit `g_a`, 10 to 18 the miss `kxa`, 19 to 27 NULL. */
    private val hit = (1L..9L).toSet()
    private val miss = (10L..18L).toSet()
    private val none = (19L..27L).toSet()

    private val operators: Map<String, Pair<Set<Long>, WhereBuilder.(Int) -> Unit>> = mapOf(
        "eq" to (hit to { eq(t.columns[it], hits[it]) }),
        "eqIfNotBlank" to (hit to { eqIfNotBlank(t.columns[it], hits[it]) }),
        "ne" to (miss to { ne(t.columns[it], hits[it]) }),
        "gt" to (miss to { gt(t.columns[it], hits[it]) }),
        "gte" to (hit + miss to { gte(t.columns[it], hits[it]) }),
        "lt" to (emptySet<Long>() to { lt(t.columns[it], hits[it]) }),
        "lte" to (hit to { lte(t.columns[it], hits[it]) }),
        "isNull" to (none to { isNull(t.columns[it]) }),
        "isNotNull" to (hit + miss to { isNotNull(t.columns[it]) }),
        "inList" to (hit to { inList(t.columns[it], listOf(hits[it], "other")) }),
        "inList empty" to (emptySet<Long>() to { inList(t.columns[it], emptyList()) }),
        "inList chunks" to (hit to { inList(t.columns[it], listOf("other", hits[it]), chunkSize = 1) }),
        "notInList" to (miss to { notInList(t.columns[it], listOf(hits[it], "other")) }),
        "notInList chunks" to (miss to { notInList(t.columns[it], listOf("other", hits[it]), chunkSize = 1) }),
        "likePrefix" to (hit to { likePrefix(t.columns[it], hits[it].take(2)) }),
        "likeContains" to (hit to { likeContains(t.columns[it], "_") }),
        "raw OR" to (hit + none to { i ->
            ifNotNull(hits[i]) { "${t.columns[i]} = ${bind(it)} OR ${t.columns[i]} IS NULL OR 'x' = ':y'" }
        }),
    )

    @BeforeAll
    fun fill() {
        handle.execute("DROP TABLE IF EXISTS dsl_combos PURGE")
        handle.execute("CREATE TABLE dsl_combos (id NUMBER(9), a VARCHAR2(9), b VARCHAR2(9), c VARCHAR2(9))")
        handle.execute(
            """
            INSERT INTO dsl_combos (id, a, b, c)
            SELECT LEVEL,
                   DECODE(TRUNC((LEVEL - 1) / 9), 0, 'g_a', 1, 'kxa'),
                   DECODE(MOD(TRUNC((LEVEL - 1) / 3), 3), 0, 'h_b', 1, 'kxb'),
                   DECODE(MOD(LEVEL - 1, 3), 0, 'i_c', 1, 'kxc')
            FROM dual CONNECT BY LEVEL <= 27
            """,
        )
    }

    @AfterAll
    fun close() = handle.close()

    private fun ids(block: WhereBuilder.() -> Unit): Set<Long> {
        val query = SelectQuery.from(t, "${t.id}") { where(block) }
        // Equal SQL with equal values has one answer, so it is asked once.
        return answers.getOrPut(query.toSql() to query.params) {
            val found = query.bindTo(handle.createQuery(query.toSql())).mapTo(long).list()
            val count = query.bindCountTo(handle.createQuery(query.toCountSql())).mapTo(long).one()
            assertEquals(found.size.toLong(), count, query.toCountSql())
            found.toSet()
        }
    }

    private fun WhereBuilder.render(node: Node) {
        when (node) {
            is Leaf -> if (node.present) operators.getValue(node.name).second(this, node.column) else eqNothing(node)
            is Group -> if (node.isAnd) and { node.children.forEach { render(it) } } else or {
                node.children.forEach { render(it) }
            }
        }
    }

    private fun WhereBuilder.eqNothing(leaf: Leaf) = likePrefix(t.columns[leaf.column], null)

    /** `null` when the whole node is skipped. */
    private fun expected(node: Node): Set<Long>? = when (node) {
        is Leaf -> if (node.present) ids { render(node) } else null
        is Group -> node.children.mapNotNull(::expected)
            .reduceOrNull { x, y -> if (node.isAnd) x intersect y else x union y }
    }

    /** All ways to write [leaves] down in this order, with groups nested up to [depth] deep. */
    private fun shapes(leaves: List<List<Node>>, depth: Int): List<List<Node>> {
        if (leaves.isEmpty()) return listOf(emptyList())
        return (1..leaves.size).flatMap { size ->
            val groups = if (depth == 0) emptyList() else shapes(leaves.take(size), depth - 1)
                .flatMap { listOf(Group(true, it), Group(false, it)) }
            val first = (if (size == 1) leaves[0] else emptyList()) + groups
            shapes(leaves.drop(size), depth).flatMap { rest -> first.map { listOf(it) + rest } }
        }
    }

    private fun check(filters: List<List<Node>>) = filters.forEach { filter ->
        val all = (1L..27L).toSet()
        val found = ids { filter.forEach { render(it) } }
        assertEquals(expected(Group(true, filter)) ?: all, found) { "$filter" }
    }

    @Test
    fun `each operator alone finds the rows written down for it`() {
        operators.forEach { (name, operator) ->
            assertEquals(operator.first, ids { operator.second(this, 0) }, name)
        }
    }

    @Test
    fun `up to three filters in every nesting, each given or skipped`() {
        val names = listOf("eq", "likeContains", "raw OR")
        val filters = (0..3).flatMap { n ->
            shapes(List(n) { i -> listOf(Leaf(names[i], i), Leaf(names[i], i, present = false)) }, depth = 2)
        }
        assertEquals(6163, filters.size)
        check(filters)
    }

    @Test
    fun `every pair of operators in every nesting`() {
        val filters = operators.keys.flatMap { first ->
            operators.keys.flatMap { second ->
                shapes(listOf(listOf(Leaf(first, 0)), listOf(Leaf(second, 1))), depth = 1)
            }
        }
        check(filters)
        assertTrue(answers.size > 500, "only ${answers.size} different queries ran")
    }
}
