package persistence.query.dsl

import org.jdbi.v3.core.statement.Query

private val QUOTED_OR_SPACE = Regex("""'[^']*'|\s+""")
private val DISTINCT = Regex("""^\s*(DISTINCT|UNIQUE)\b""", RegexOption.IGNORE_CASE)

/** The sort orders one query offers. Only an enum can be passed to [SelectQueryBuilder.orderBy]. */
interface OrderSort {
    /** What follows `ORDER BY`. */
    val orderBySql: String
}

/** The optional parts of a [SelectQuery]; see [SelectQuery.from]. */
@QueryDsl
class SelectQueryBuilder internal constructor(root: TableAlias) {
    internal val params = ParamRegistry()
    internal val where = WhereBuilder(params, isAnd = true)
    internal val relations = linkedMapOf(root.alias.lowercase() to "FROM $root")
    internal var sort: OrderSort? = null
    internal var limit: Int? = null

    /**
     * Joins [table] on the raw condition [on]. Repeating the same join is fine, another one for its alias is an error.
     * Only for 1:1 and N:1: a 1:N join multiplies rows and breaks [limit] and the count, so filter with `EXISTS`.
     */
    fun join(table: TableAlias, on: String) = register("JOIN", table, on)

    /** [join], keeping rows without a match. */
    fun leftJoin(table: TableAlias, on: String) = register("LEFT JOIN", table, on)

    /** Binds [value] for a join condition. To repeat that join, repeat the placeholder: a new one is another join. */
    fun bind(value: Any): String = params.bind(value)

    /** The filter. Repeated calls add to the same `AND` group. */
    fun where(block: WhereBuilder.() -> Unit) = where.block()

    /** Sorts by one of the orders the enum offers. */
    fun <S> orderBy(sort: S) where S : Enum<S>, S : OrderSort {
        this.sort = sort
    }

    /** `FETCH FIRST rows ROWS ONLY`. Ask for one row more than the page to learn whether there is a next page. */
    fun limit(rows: Int) {
        require(rows > 0) { "limit must be positive, not $rows" }
        limit = rows
    }

    private fun register(kind: String, table: TableAlias, on: String) {
        requireRawSql(on, "join condition of $table")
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
        val notJoined = builder.where.usedAliases.filter { it.lowercase() !in builder.relations }
        check(notJoined.isEmpty()) { "The filter uses $notJoined, which this query does not join" }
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

    /** The query, to be bound with [bindTo]. */
    fun toSql(): String = "SELECT $select\n$source$page"

    /** Counts the rows of the same joins and filter, without order and limit; to be bound with [bindCountTo]. */
    fun toCountSql(): String {
        check(!DISTINCT.containsMatchIn(select)) { "COUNT(*) would not count the rows of a DISTINCT projection" }
        return "SELECT COUNT(*)\n$source"
    }

    /** Binds the values of [toSql]. */
    fun bindTo(query: Query): Query = bindAll(params, query)

    /** Binds the values of [toCountSql]. */
    fun bindCountTo(query: Query): Query = bindAll(countParams, query)

    companion object {
        /** Selects [select], a fixed and trusted projection, from [table]. */
        fun from(table: TableAlias, select: String, block: SelectQueryBuilder.() -> Unit = {}): SelectQuery =
            SelectQuery(select, SelectQueryBuilder(table).apply(block))
    }
}
