package dev.oraquery.detekt

import dev.detekt.api.Config
import dev.detekt.api.Rule
import dev.detekt.test.lint
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Each snippet is the body of a function; `§` stands for a dollar sign. */
class OracleQueryRulesTest {
    private fun findings(rule: Rule, body: String): Int =
        rule.lint("fun f(jdbi: Jdbi, h: Handle, name: String, ids: List<Long>) {\n$body\n}".replace('§', '$')).size

    private fun assertViolation(rule: Rule, body: String) = assertEquals(1, findings(rule, body), body)

    private fun assertClean(rule: Rule, body: String) = assertEquals(0, findings(rule, body), body)

    @Test
    fun `the rule set offers every rule under its own name`() {
        val names = OracleQueryRules().instance().rules.keys.map { it.value }.toSet()
        assertEquals(
            setOf("ReservedQueryParameter", "InterpolatedSql", "ParameterIsNullOr", "JdbiHandleInLoop"),
            names,
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            """val sql = "SELECT 1 FROM t WHERE a = :__qb_0"""",
            """val sql = "SELECT 1 FROM t WHERE a IN (<__qb_3>)"""",
            """val sql = "SELECT 1 FROM t " + "WHERE a = :__qb_0"""",
            """h.createQuery(SQL).bind("__qb_0", name)""",
        ],
    )
    fun `a hand-written reserved parameter is reported`(body: String) =
        assertViolation(ReservedQueryParameter(Config.empty), body)

    @ParameterizedTest
    @ValueSource(strings = ["""val sql = "WHERE a = :limit"""", """val prefix = "__qb_""""])
    fun `other parameter names are fine`(body: String) = assertClean(ReservedQueryParameter(Config.empty), body)

    @ParameterizedTest
    @ValueSource(
        strings = [
            """h.createQuery("SELECT 1 FROM t WHERE a = '§name'")""",
            """h.createUpdate("DELETE FROM §{table(name)}")""",
            """h.createQuery("SELECT 1 FROM t WHERE a = " + name)""",
            """h.createQuery("SELECT 1 FROM t WHERE a = %s".format(name))""",
            """h.createQuery(buildString { append("SELECT 1"); append(name) })""",
            """val sql = "SELECT 1 FROM §name"; h.createQuery(sql)""",
            """var sql = "SELECT 1"; if (name != "") sql += " WHERE a = §name"; h.createQuery(sql)""",
            """var sql = "SELECT 1"; sql = sql + name; h.createQuery(sql)""",
            "h.createQuery(\"\"\"\n SELECT 1 FROM §name\n\"\"\".trimIndent())",
            """h.createQuery(if (ids.isEmpty()) "SELECT 1" else "SELECT §name")""",
            """h.createQuery("SELECT 1 §{q.toWhereSql()} ORDER BY §name")""",
            """h.execute("DROP TABLE §name")""",
            """h.createQuery(buildSql(name))""",
            """h.createQuery("SELECT 1 FROM X".replace("X", name))""",
            """ifNotNull(name) { "l.sku = '§it'" }""",
            """ifNotNull(name) { sku -> "l.sku = '§{sku.trim()}'" }""",
            """ifNotNull(name to 1) { (a, b) -> "l.sku = §{bind(a)} AND l.no = §b" }""",
            """ifTrue(true) { val sql = "x"; "l.no = §it" }""",
        ],
    )
    fun `anything else than DSL output inside SQL is reported`(body: String) =
        assertViolation(InterpolatedSql(Config.empty), body)

    @ParameterizedTest
    @ValueSource(
        strings = [
            """h.createQuery("SELECT 1 FROM t WHERE a = :a")""",
            """h.createQuery(q.toSql())""",
            """h.createQuery(q.toCountSql())""",
            """h.createQuery("SELECT 1 FROM t §{w.toWhereSql()}")""",
            """h.createUpdate("DELETE FROM t WHERE a = :a §{w.toAndSql()}")""",
            """val filter = w.toAndSql(); h.createQuery("SELECT 1 FROM t WHERE a = :a §filter")""",
            """val sql = "SELECT 1 " + "FROM t"; h.createQuery(sql)""",
            "h.createQuery(\"\"\"\n SELECT 1 FROM t\n\"\"\".trimIndent())",
            """h.createQuery(Statements.LOCK_NEXT)""",
            """h.createQuery(file.readText())""",
            """ifNotNull(name) { "EXISTS (SELECT 1 FROM §l WHERE §{l.id} = §{o.id} AND §{l.sku} = §{bind(it)})" }""",
            """ifNotNull(name) { c -> val p = bind(c.at); "§{o.at} < §p" }""",
            """log("§name")""",
        ],
    )
    fun `literals and DSL output are fine`(body: String) = assertClean(InterpolatedSql(Config.empty), body)

    @ParameterizedTest
    @ValueSource(
        strings = [
            """val sql = "WHERE (:name IS NULL OR name = :name)"""",
            """val sql = "where :name is null or name = :name"""",
            """val sql = "WHERE (:name) IS NULL OR name = :name"""",
            """val sql = "WHERE (:name IS NULL) OR name = :name"""",
            """val sql = "WHERE (name = :name OR :name IS NULL)"""",
            """val sql = "WHERE (:name IS NULL " + "OR name = :name)"""",
            "val sql = \"\"\"\n WHERE (:name IS NULL\n OR name = :name)\n\"\"\"",
            """val sql = "§{bind(name)} IS NULL OR name = 1"""",
            """val p = bind(name); val sql = "§p IS NULL OR name = §p"""",
        ],
    )
    fun `a parameter that switches off its own filter is reported`(body: String) =
        assertViolation(ParameterIsNullOr(Config.empty), body)

    @ParameterizedTest
    @ValueSource(
        strings = [
            """val sql = "WHERE (closed_at IS NULL OR closed_at > :now)"""",
            """val sql = "WHERE (§{o.closedAt} IS NULL OR §{o.closedAt} > :now)"""",
            """val sql = "WHERE a = :a OR b IS NULL"""",
        ],
    )
    fun `a nullable column is fine`(body: String) = assertClean(ParameterIsNullOr(Config.empty), body)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "for (id in ids) { jdbi.withHandle { load(it, id) } }",
            "while (true) { jdbi.useHandle { work(it) } }",
            "do { val n = jdbi.withHandle { work(it) } } while (n > 0)",
            "ids.forEach { id -> jdbi.useHandle { load(it, id) } }",
            "ids.map { id -> jdbi.withHandle { load(it, id) } }",
            "ids.map { id -> if (id > 0) { jdbi.withHandle { load(it, id) } } else null }",
            "ids.mapNotNull { id -> jdbi.withHandle { load(it, id) } }",
        ],
    )
    fun `a handle per element is reported`(body: String) = assertViolation(JdbiHandleInLoop(Config.empty), body)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "jdbi.withHandle { h -> ids.map { load(h, it) } }",
            "for (row in jdbi.withHandle { all(it) }) { print(row) }",
            "jdbi.withHandle { all(it) }.map { it.id }",
            "ids.forEach { fun later() { jdbi.useHandle { work(it) } } }",
        ],
    )
    fun `one handle for all elements is fine`(body: String) = assertClean(JdbiHandleInLoop(Config.empty), body)
}
