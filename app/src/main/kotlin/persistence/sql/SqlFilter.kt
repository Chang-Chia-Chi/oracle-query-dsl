package persistence.sql

import org.jdbi.v3.core.statement.SqlStatement

/**
 * A finished filter for hand-written SQL, e.g. a `FOR UPDATE SKIP LOCKED` or a CTE the DSL does not write.
 * One statement takes one of these.
 */
class SqlFilter private constructor(private val predicate: String, private val bound: Map<String, Bound>) {
    /** What [bindTo] binds, by parameter name. */
    val params: Map<String, Any?> get() = bound.mapValues { it.value.value }

    /** `""` or `WHERE ...`, for SQL without a condition of its own. */
    fun toWhereSql(): String = if (predicate.isEmpty()) "" else "WHERE $predicate"

    /** `""` or `AND (...)`, to follow a fixed condition. */
    fun toAndSql(): String = if (predicate.isEmpty()) "" else "AND ($predicate)"

    /** Binds the values of this filter; [statement] may have parameters of its own. */
    fun <S : SqlStatement<S>> bindTo(statement: S): S = statement.bindParams(bound)

    /** The blocks of a [SqlFilter]. */
    @SqlDsl
    class Builder internal constructor() {
        internal val params = Params()
        private val scope = Scope(params)
        internal val where = WhereScope(scope)
        internal val optional = OptionalScope(scope)

        /** Required conditions. */
        fun where(block: WhereScope.() -> Unit) = where.block()

        /** Optional conditions. */
        fun optional(block: OptionalScope.() -> Unit) = optional.block()
    }

    companion object {
        /** Builds a filter; its conditions are joined with `AND`. */
        fun build(block: Builder.() -> Unit): SqlFilter {
            val builder = Builder().apply(block)
            val predicate = (builder.where.predicates + builder.optional.predicates).joinToString(" AND ")
            return SqlFilter(predicate, builder.params.snapshot())
        }
    }
}
