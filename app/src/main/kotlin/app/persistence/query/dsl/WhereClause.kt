package app.persistence.query.dsl

import org.jdbi.v3.core.statement.SqlStatement

internal const val LIKE_ESCAPE = """ESCAPE '\'"""
private const val IN_CHUNK_SIZE = 900
private const val MAX_IN_LIST = 1000
private val LIKE_SPECIAL = Regex("""[\\%_]""")

@DslMarker
annotation class QueryDsl

/**
 * Collects the predicates of one `AND` or `OR` group. Every operator skips a `null` value; `""` is rejected because
 * Oracle reads it as `NULL`.
 */
@QueryDsl
@Suppress("TooManyFunctions") // one function per SQL operator is the point of the class
class WhereBuilder internal constructor(private val params: ParamRegistry, private val isAnd: Boolean) {
    private val predicates = mutableListOf<String>()
    private val equalColumns = mutableSetOf<String>()

    /** At most once per column in an `AND` group, counting calls with `null`, so a clash does not wait for real data. */
    fun <T : Any> eq(column: BoundColumn<T>, value: T?) {
        require(!isAnd || equalColumns.add(column.qualifiedName.lowercase())) {
            "Duplicate eq on $column in one AND group: use inList or an or { } group"
        }
        compare(column, "=", value)
    }

    fun eqIfNotBlank(column: BoundColumn<String>, value: String?) = eq(column, value?.ifBlank { null })

    /** Like SQL `<>`, this does not match rows where the column is `NULL`. */
    fun <T : Any> ne(column: BoundColumn<T>, value: T?) = compare(column, "<>", value)

    fun <T : Any> gt(column: BoundColumn<T>, value: T?) = compare(column, ">", value)

    fun <T : Any> gte(column: BoundColumn<T>, value: T?) = compare(column, ">=", value)

    fun <T : Any> lt(column: BoundColumn<T>, value: T?) = compare(column, "<", value)

    fun <T : Any> lte(column: BoundColumn<T>, value: T?) = compare(column, "<=", value)

    fun isNull(column: BoundColumn<*>) = add("$column IS NULL")

    fun isNotNull(column: BoundColumn<*>) = add("$column IS NOT NULL")

    /** `null` means no filter; an empty collection matches nothing. */
    fun <T : Any> inList(column: BoundColumn<T>, values: Collection<T>?, chunkSize: Int = IN_CHUNK_SIZE) {
        if (values != null) add(if (values.isEmpty()) "1 = 0" else chunked(column, "IN", " OR ", values, chunkSize))
    }

    /** `null` and an empty collection both mean no filter. */
    fun <T : Any> notInList(column: BoundColumn<T>, values: Collection<T>?, chunkSize: Int = IN_CHUNK_SIZE) {
        if (!values.isNullOrEmpty()) add(chunked(column, "NOT IN", " AND ", values, chunkSize))
    }

    fun likePrefix(column: BoundColumn<String>, value: String?) = like(column, value, "")

    fun likeContains(column: BoundColumn<String>, value: String?) = like(column, value, "%")

    fun and(block: WhereBuilder.() -> Unit) = group(isAnd = true, block)

    fun or(block: WhereBuilder.() -> Unit) = group(isAnd = false, block)

    /** Adds the raw predicate [sql] returns, in parentheses. Values go through [bind], never into the string. */
    fun <V : Any> ifNotNull(value: V?, sql: (V) -> String) {
        if (value != null) raw(sql(value))
    }

    /** Adds the raw predicate [sql] returns, in parentheses. Values go through [bind], never into the string. */
    fun ifTrue(condition: Boolean, sql: () -> String) {
        if (condition) raw(sql())
    }

    /** Binds [value] and returns its placeholder, which a raw predicate may use more than once. */
    fun bind(value: Any): String = params.bind(value)

    internal fun render(): String = predicates.joinToString(if (isAnd) " AND " else " OR ")

    private fun add(predicate: String) {
        predicates += predicate
    }

    private fun raw(sql: String) {
        require(sql.isNotBlank()) { "A raw predicate must not be blank" }
        add("($sql)")
    }

    private fun <T : Any> compare(column: BoundColumn<T>, operator: String, value: T?) {
        if (value != null) add("$column $operator ${bind(column.column.serialize(value))}")
    }

    private fun like(column: BoundColumn<String>, value: String?, lead: String) {
        if (value.isNullOrBlank()) return
        val escaped = value.replace(LIKE_SPECIAL) { "\\${it.value}" }
        add("$column LIKE ${bind("$lead$escaped%")} $LIKE_ESCAPE")
    }

    private fun group(isAnd: Boolean, block: WhereBuilder.() -> Unit) {
        val sql = WhereBuilder(params, isAnd).apply(block).render()
        if (sql.isNotEmpty()) add("($sql)")
    }

    private fun <T : Any> chunked(
        column: BoundColumn<T>,
        operator: String,
        joiner: String,
        values: Collection<T>,
        chunkSize: Int,
    ): String {
        require(chunkSize in 1..MAX_IN_LIST) { "chunkSize must be between 1 and $MAX_IN_LIST, not $chunkSize" }
        val chunks = values.map(column.column.serialize).distinct().chunked(chunkSize)
            .map { "$column $operator (${params.bindList(it)})" }
        return chunks.singleOrNull() ?: chunks.joinToString(joiner, "(", ")")
    }
}

/** A finished dynamic filter for hand-written SQL. One statement takes one of these. */
class WhereClause internal constructor(private val predicate: String, val params: Map<String, Any>) {
    /** `""` or `WHERE ...`, for SQL without a condition of its own. */
    fun toWhereSql(): String = if (predicate.isEmpty()) "" else "WHERE $predicate"

    /** `""` or `AND (...)`, to follow a fixed condition. */
    fun toAndSql(): String = if (predicate.isEmpty()) "" else "AND ($predicate)"

    fun <S : SqlStatement<S>> bindTo(statement: S): S = bindAll(params, statement)

    companion object {
        fun build(block: WhereBuilder.() -> Unit): WhereClause {
            val params = ParamRegistry()
            val predicate = WhereBuilder(params, isAnd = true).apply(block).render()
            return WhereClause(predicate, params.snapshot())
        }
    }
}
