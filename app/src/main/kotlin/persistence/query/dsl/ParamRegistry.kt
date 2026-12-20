package persistence.query.dsl

import org.jdbi.v3.core.statement.SqlStatement
import org.jdbi.v3.core.statement.SqlStatements
import org.jdbi.v3.core.statement.TemplateEngine

private const val RESERVED = "__qb_"
private val ESCAPE_CLAUSE = Regex("""ESCAPE\s+'\\'""", RegexOption.IGNORE_CASE)

/** Numbers every bound value of one query from a single counter, under names no hand-written SQL may use. */
internal class ParamRegistry {
    private val values = linkedMapOf<String, Any>()

    /** A copy: what is bound later, such as the row limit, does not show up in it. */
    fun snapshot(): Map<String, Any> = values.toMap()

    fun bind(value: Any): String {
        require(value !is Iterable<*>) { "bind() takes one value; use inList or notInList for a collection" }
        return ":${register(value, listOf(value))}"
    }

    fun bindList(elements: List<Any>): String = "<${register(elements, elements)}>"

    private fun register(value: Any, scalars: List<Any>): String {
        require(scalars.none { it == "" }) {
            "Oracle treats \"\" as NULL, so no comparison with it is ever true: " +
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
    statement.configure(SqlStatements::class.java) { it.templateEngine = escapeClauseSafe(it.templateEngine) }
    params.forEach { (name, value) ->
        if (value is List<*>) statement.bindList(name, value) else statement.bind(name, value)
    }
    return statement
}

/**
 * JDBI's lexers read the `\'` of `ESCAPE '\'` as an escaped quote, so the literal runs on to the next quote and
 * every parameter in between is lost. A comment holding one quote ends the literal for them; Oracle ignores it.
 *
 * Implements only `render`, the one method all JDBI 3 versions have. The price is JDBI's template cache: a statement
 * is scanned again each time it runs. Override `parse` as well if that ever shows in a profile.
 */
private fun escapeClauseSafe(engine: TemplateEngine) = TemplateEngine { sql, ctx ->
    engine.render(sql.replace(ESCAPE_CLAUSE) { "${it.value}/*'*/" }, ctx)
}
