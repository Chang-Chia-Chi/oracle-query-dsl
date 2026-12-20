package app.persistence.query.dsl

import org.jdbi.v3.core.config.ConfigRegistry
import org.jdbi.v3.core.statement.SqlStatement
import org.jdbi.v3.core.statement.SqlStatements
import org.jdbi.v3.core.statement.StatementContext
import org.jdbi.v3.core.statement.TemplateEngine

private const val RESERVED = "__qb_"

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
    statement.configure(SqlStatements::class.java) { it.templateEngine = EscapeClauseTemplateEngine(it.templateEngine) }
    params.forEach { (name, value) ->
        if (value is List<*>) statement.bindList(name, value) else statement.bind(name, value)
    }
    return statement
}

/**
 * JDBI's lexers read the `\'` of `ESCAPE '\'` as an escaped quote, so the literal runs on to the next quote and
 * every parameter in between is lost. A comment holding one quote ends the literal for them; Oracle ignores it.
 * A data class, because JDBI keys its template cache by engine.
 */
private data class EscapeClauseTemplateEngine(private val delegate: TemplateEngine) : TemplateEngine {
    override fun render(template: String, ctx: StatementContext): String = delegate.render(closeQuote(template), ctx)

    override fun parse(template: String, config: ConfigRegistry) = delegate.parse(closeQuote(template), config)

    private fun closeQuote(sql: String) = sql.replace(LIKE_ESCAPE, "$LIKE_ESCAPE/*'*/")
}
