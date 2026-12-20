package persistence.query.dsl

import org.jdbi.v3.core.statement.SqlStatement

private const val RESERVED = "__qb_"

/** Numbers every bound value of one query from a single counter, under names no hand-written SQL may use. */
internal class ParamRegistry {
    private val values = linkedMapOf<String, Any>()

    /** A copy: what is bound later, such as the row limit, does not show up in it. */
    fun snapshot(): Map<String, Any> = values.toMap()

    fun bind(value: Any, target: String = "bind()"): String {
        require(value !is Iterable<*>) { "bind() takes one value; use inList or notInList for a collection" }
        return ":${register(value, listOf(value), target)}"
    }

    fun bindList(elements: List<Any>, target: String): String = "<${register(elements, elements, target)}>"

    private fun register(value: Any, scalars: List<Any>, target: String): String {
        require(scalars.none { it == "" }) {
            "\"\" given for $target. Oracle treats it as NULL, so no comparison with it is ever true: " +
                "normalize \"\" to null, use eqIfNotBlank, or use isNull"
        }
        return "$RESERVED${values.size}".also { values[it] = value }
    }
}

internal fun <S : SqlStatement<S>> bindAll(params: Map<String, Any>, statement: S): S {
    check(statement.context.getAttribute(RESERVED) == null) {
        "This statement already carries one query DSL clause; a second one reuses the same parameter names"
    }
    statement.define(RESERVED, true)
    params.forEach { (name, value) ->
        if (value is List<*>) statement.bindList(name, value) else statement.bind(name, value)
    }
    return statement
}

/**
 * Checks SQL text written by the caller. JDBI's lexers read `\'` as an escaped quote, so the literal would run on to
 * the next quote and every parameter in between would be lost.
 */
internal fun requireRawSql(sql: String, what: String) {
    require(sql.isNotBlank()) { "The $what must not be blank" }
    require("\\'" !in sql) { "JDBI misreads a backslash before a quote in the $what: write CHR(92), or bind the value" }
}
