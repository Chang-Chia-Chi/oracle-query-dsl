package persistence.sql

import org.jdbi.v3.core.statement.SqlStatement

/** Prefix of every generated parameter; hand-written SQL may not use it. Shared with the read-only DSL. */
private const val RESERVED = "__qb_"

/** One bound value with the type it binds as: Oracle refuses a NULL without a SQL type (ORA-17004). */
internal class Bound(val value: Any?, val type: Class<*>)

/** Numbers the values of one statement from a single counter. */
internal class Params {
    private val values = linkedMapOf<String, Bound>()

    /** A copy: what is bound later, such as a row limit, does not show in it. */
    fun snapshot(): Map<String, Bound> = values.toMap()

    /** Registers [value] for [target] and returns its placeholder. */
    fun bind(value: Any?, type: Class<*>, target: String): String {
        require(value !is Iterable<*>) { "A collection given for $target: use isIn or notIn" }
        require(value != "") {
            "\"\" given for $target. Oracle stores it as NULL, so no comparison with it is ever true: " +
                "use null, setNull or the optional { } block"
        }
        return ":$RESERVED${values.size}".also { values[it.drop(1)] = Bound(value, type) }
    }

    /** [bind] for a value compared with or written to [expression]. */
    fun bind(expression: Expression<*>, value: Any?) = bind(value, expression.type, expression.sql)
}

/** Binds [params] by type. One statement takes the values of one DSL object: two would reuse the names. */
internal fun <S : SqlStatement<S>> S.bindParams(params: Map<String, Bound>): S {
    check(context.getAttribute(RESERVED) == null) {
        "This statement already carries one query DSL object; a second one reuses the same parameter names"
    }
    define(RESERVED, true)
    params.forEach { (name, bound) -> bindByType(name, bound.value, bound.type) }
    return this
}

/**
 * Checks SQL text written by the caller. JDBI's lexer reads `\'` as an escaped quote, so the literal would run on to
 * the next quote and every parameter in between would be lost.
 */
internal fun requireRawSql(sql: String, what: String) {
    require(sql.isNotBlank()) { "The $what must not be blank" }
    require("\\'" !in sql) { "JDBI misreads a backslash before a quote in the $what: write CHR(92), or bind the value" }
}

/** Ends [sql] with a line break when it has a `--` comment, so that the comment stops there. */
internal fun fenced(sql: String) = if ("--" in sql) "$sql\n" else sql

/** One clause per line, so that a `--` comment in trusted text cannot swallow the clauses after it. */
internal fun lines(vararg clauses: String?) = clauses.filterNotNull().filter { it.isNotEmpty() }.joinToString("\n")
