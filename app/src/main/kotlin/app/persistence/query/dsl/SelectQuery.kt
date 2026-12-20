package app.persistence.query.dsl

import org.jdbi.v3.core.statement.Query

private val QUOTED_OR_SPACE = Regex("""'[^']*'|\s+""")
private val DISTINCT = Regex("""^\s*(DISTINCT|UNIQUE)\b""", RegexOption.IGNORE_CASE)

/** The sort orders one query offers. Only an enum can be passed to [SelectQueryBuilder.orderBy]. */
interface OrderSort {
    /** What follows `ORDER BY`. */
    val orderBySql: String
}

@QueryDsl
class SelectQueryBuilder internal constructor(root: TableAlias) {
    internal val params = ParamRegistry()
    internal val where = WhereBuilder(params, isAnd = true)
    internal val relations = linkedMapOf(root.alias.lowercase() to "FROM $root")
    internal var sort: OrderSort? = null
    internal var limit: Int? = null

    /**
     * Joins [table] at most once per alias; repeating the same join is fine, a different one for the alias is an error.
     * Only for 1:1 and N:1: a 1:N join multiplies rows and breaks [limit] and the count, so filter with `EXISTS`.
     */
    fun join(table: TableAlias, on: String) = register("JOIN", table, on)

    /** [join], keeping rows without a match. */
    fun leftJoin(table: TableAlias, on: String) = register("LEFT JOIN", table, on)

    /** Binds [value] for a join condition. To repeat that join, repeat the placeholder: a new one is another join. */
    fun bind(value: Any): String = params.bind(value)

    /** Repeated calls add to the same `AND` group. */
    fun where(block: WhereBuilder.() -> Unit) = where.block()

    fun <S> orderBy(sort: S) where S : Enum<S>, S : OrderSort {
        this.sort = sort
    }

    fun limit(rows: Int) {
        require(rows > 0) { "limit must be positive, not $rows" }
        limit = rows
    }

    private fun register(kind: String, table: TableAlias, on: String) {
        require(on.isNotBlank()) { "The join condition of $table must not be blank" }
        val joinSql = "$kind $table ON $on"
        val known = relations.putIfAbsent(table.alias.lowercase(), joinSql) ?: return
        check(normalize(known) == normalize(joinSql)) {
            "Alias '${table.alias}' already stands for [$known] and cannot also be [$joinSql]"
        }
    }

    private fun normalize(sql: String) =
        sql.trim().replace(QUOTED_OR_SPACE) { if (it.value.startsWith("'")) it.value else " " }
}

/** An immutable query with a fixed projection and dynamic joins, filter, order and row limit. */
class SelectQuery private constructor(private val select: String, builder: SelectQueryBuilder) {
    private val source: String
    private val page: String

    /** What [bindCountTo] binds: the values of the joins and the filter. */
    val countParams: Map<String, Any>

    /** What [bindTo] binds: [countParams] and the row limit. */
    val params: Map<String, Any>

    init {
        val where = WhereClause(builder.where.render(), emptyMap()).toWhereSql()
        // One clause per line, so a `--` comment in a fragment cannot swallow the WHERE clause.
        source = (builder.relations.values + where).filter { it.isNotEmpty() }.joinToString("\n")
        countParams = builder.params.snapshot()
        page = listOfNotNull(
            builder.sort?.let { "\nORDER BY ${it.orderBySql}" },
            builder.limit?.let { "\nFETCH FIRST ${builder.params.bind(it)} ROWS ONLY" },
        ).joinToString("")
        params = builder.params.snapshot()
    }

    fun toSql(): String = "SELECT $select\n$source$page"

    /** Counts the rows of the same joins and filter, without order and limit. */
    fun toCountSql(): String {
        check(!DISTINCT.containsMatchIn(select)) { "COUNT(*) would not count the rows of a DISTINCT projection" }
        return "SELECT COUNT(*)\n$source"
    }

    fun bindTo(query: Query): Query = bindAll(params, query)

    fun bindCountTo(query: Query): Query = bindAll(countParams, query)

    companion object {
        fun from(table: TableAlias, select: String, block: SelectQueryBuilder.() -> Unit = {}): SelectQuery =
            SelectQuery(select, SelectQueryBuilder(table).apply(block))
    }
}
