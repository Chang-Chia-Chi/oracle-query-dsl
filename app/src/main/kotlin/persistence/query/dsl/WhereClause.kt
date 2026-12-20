package persistence.query.dsl

import org.jdbi.v3.core.statement.SqlStatement

private const val IN_CHUNK_SIZE = 900
private const val MAX_IN_LIST = 1000
private val LIKE_SPECIAL = Regex("""[\\%_]""")

/** Keeps the functions of an outer block out of reach inside a nested one. */
@DslMarker
annotation class QueryDsl

/**
 * Collects the predicates of one `AND` or `OR` group. Every operator skips a `null` value; `""` is rejected because
 * Oracle reads it as `NULL`.
 */
@QueryDsl
@Suppress("TooManyFunctions") // one function per SQL operator is the point of the class
class WhereBuilder internal constructor(
    private val params: ParamRegistry,
    private val isAnd: Boolean,
    internal val usedAliases: MutableSet<String> = mutableSetOf(),
) {
    private val predicates = mutableListOf<String>()
    private val equalColumns = mutableSetOf<String>()

    /**
     * `column = value`. At most once per column in an `AND` group; a call with `null` counts too, so that a clash shows
     * in the first test and not only when both values happen to be set.
     */
    fun <T : Any> eq(column: BoundColumn<T>, value: T?) {
        require(!isAnd || equalColumns.add(column.qualifiedName.lowercase())) {
            "Duplicate eq on $column in one AND group: use inList or an or { } group"
        }
        compare(column, "=", value)
    }

    /** [eq] for form input: `null`, `""` and blanks mean no filter. */
    fun eqIfNotBlank(column: BoundColumn<String>, value: String?) = eq(column, value?.ifBlank { null })

    /** `column <> value`. As in SQL, a row whose column is `NULL` does not match. */
    fun <T : Any> ne(column: BoundColumn<T>, value: T?) = compare(column, "<>", value)

    /** `column > value`. */
    fun <T : Any> gt(column: BoundColumn<T>, value: T?) = compare(column, ">", value)

    /** `column >= value`. */
    fun <T : Any> gte(column: BoundColumn<T>, value: T?) = compare(column, ">=", value)

    /** `column < value`. */
    fun <T : Any> lt(column: BoundColumn<T>, value: T?) = compare(column, "<", value)

    /** `column <= value`. */
    fun <T : Any> lte(column: BoundColumn<T>, value: T?) = compare(column, "<=", value)

    /** `column IS NULL`, always added. */
    fun isNull(column: BoundColumn<*>) = add(column, "$column IS NULL")

    /** `column IS NOT NULL`, always added. */
    fun isNotNull(column: BoundColumn<*>) = add(column, "$column IS NOT NULL")

    /** `column IN (...)`. `null` means no filter; an empty collection matches nothing. */
    fun <T : Any> inList(column: BoundColumn<T>, values: Collection<T>?, chunkSize: Int = IN_CHUNK_SIZE) {
        if (values == null) return
        add(column, if (values.isEmpty()) "1 = 0" else chunked(column, "IN", " OR ", values, chunkSize))
    }

    /** `column NOT IN (...)`. `null` and an empty collection both mean no filter. */
    fun <T : Any> notInList(column: BoundColumn<T>, values: Collection<T>?, chunkSize: Int = IN_CHUNK_SIZE) {
        if (!values.isNullOrEmpty()) add(column, chunked(column, "NOT IN", " AND ", values, chunkSize))
    }

    /** Starts with [value], whose `%`, `_` and `\` are ordinary characters. `null` and blanks mean no filter. */
    fun likePrefix(column: BoundColumn<String>, value: String?) = like(column, value, "")

    /** Contains [value], whose `%`, `_` and `\` are ordinary characters. `null` and blanks mean no filter. */
    fun likeContains(column: BoundColumn<String>, value: String?) = like(column, value, "%")

    /** A nested group joined with `AND`; left out when it stays empty. */
    fun and(block: WhereBuilder.() -> Unit) = group(isAnd = true, block)

    /** A nested group joined with `OR`; left out when it stays empty. */
    fun or(block: WhereBuilder.() -> Unit) = group(isAnd = false, block)

    /** Adds the raw predicate [sql] makes of [value], in parentheses. Put values in with [bind], never with `$`. */
    fun <V : Any> ifNotNull(value: V?, sql: (V) -> String) {
        if (value != null) raw(sql(value))
    }

    /** Adds the raw predicate [sql] returns, in parentheses. Put values in with [bind], never with `$`. */
    fun ifTrue(condition: Boolean, sql: () -> String) {
        if (condition) raw(sql())
    }

    /** Binds [value] and returns its placeholder, which a raw predicate may use more than once. */
    fun bind(value: Any): String = params.bind(value)

    /** [bind] for a value of [column], stored the way that column stores it. */
    fun <T : Any> bind(column: BoundColumn<T>, value: T): String =
        params.bind(column.column.serialize(value), column.qualifiedName)

    internal fun render(): String = predicates.joinToString(if (isAnd) " AND " else " OR ")

    private fun add(column: BoundColumn<*>, predicate: String) {
        usedAliases += column.alias
        predicates += predicate
    }

    private fun raw(sql: String) {
        requireRawSql(sql, "raw predicate")
        predicates += "($sql)"
    }

    private fun <T : Any> compare(column: BoundColumn<T>, operator: String, value: T?) {
        if (value != null) add(column, "$column $operator ${bind(column, value)}")
    }

    private fun like(column: BoundColumn<String>, value: String?, lead: String) {
        if (value.isNullOrBlank()) return
        val escaped = column.column.serialize(value).toString().replace(LIKE_SPECIAL) { "\\${it.value}" }
        // CHR(92) is the backslash: JDBI would misread the literal '\'.
        add(column, "$column LIKE ${bind("$lead$escaped%")} ESCAPE CHR(92)")
    }

    private fun group(isAnd: Boolean, block: WhereBuilder.() -> Unit) {
        val sql = WhereBuilder(params, isAnd, usedAliases).apply(block).render()
        if (sql.isNotEmpty()) predicates += "($sql)"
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
            .map { "$column $operator (${params.bindList(it, column.qualifiedName)})" }
        return chunks.singleOrNull() ?: chunks.joinToString(joiner, "(", ")")
    }
}

/** A finished dynamic filter for hand-written SQL. One statement takes one of these. */
class WhereClause internal constructor(
    private val predicate: String,
    /** What [bindTo] binds, by parameter name. */
    val params: Map<String, Any>,
) {
    /** `""` or `WHERE ...`, for SQL without a condition of its own. */
    fun toWhereSql(): String = if (predicate.isEmpty()) "" else "WHERE $predicate"

    /** `""` or `AND (...)`, to follow a fixed condition. */
    fun toAndSql(): String = if (predicate.isEmpty()) "" else "AND ($predicate)"

    /** Binds the values of this clause; [statement] may have parameters of its own. */
    fun <S : SqlStatement<S>> bindTo(statement: S): S = bindAll(params, statement)

    companion object {
        /** Builds a clause; the predicates of [block] are joined with `AND`. */
        fun build(block: WhereBuilder.() -> Unit): WhereClause {
            val params = ParamRegistry()
            val predicate = WhereBuilder(params, isAnd = true).apply(block).render()
            return WhereClause(predicate, params.snapshot())
        }
    }
}
