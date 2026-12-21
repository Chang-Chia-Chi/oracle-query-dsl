package persistence.sql

import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.kotlin.KotlinMapper
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.full.primaryConstructor

/** Rows of [table], mapped to its row class: `selectFrom(t) { where { t.id eq id } }.list(handle)`. */
fun <R : Any> selectFrom(table: Table<R>, block: SelectBuilder.() -> Unit = {}): Query<R> =
    Query(table.rowType, table.rowColumns(), SelectBuilder(table).apply(block))

/**
 * Reads [items] into [R], matched by property name: `selectInto<TicketWithTeam>(t.id, t.title, p.team).from(t) {...}`.
 * An item whose name differs goes through [into].
 */
inline fun <reified R : Any> selectInto(vararg items: Selectable): Projection<R> = Projection(R::class, items.toList())

/** The projection of a query that still needs its table; see [selectInto]. */
class Projection<R : Any> @PublishedApi internal constructor(
    private val target: KClass<R>,
    private val items: List<Selectable>,
) {
    /** Reads from [table]; [block] adds joins, filters, grouping, order and paging. */
    fun from(table: Table<*>, block: SelectBuilder.() -> Unit = {}): Query<R> =
        Query(target, items, SelectBuilder(table).apply(block))
}

internal class Join(val kind: String, val table: Table<*>, val on: WhereScope.() -> Unit, val ifUsed: Boolean)

/** The parts of a query besides its projection. */
@SqlDsl
@Suppress("TooManyFunctions") // one function per SQL clause is the point of the class
class SelectBuilder internal constructor(internal val root: Table<*>) {
    internal val params = Params()
    internal val scope = Scope(params)
    internal val where = WhereScope(scope)
    internal val optional = OptionalScope(scope)
    internal val havingScope = Scope(params, allowAggregates = true, clause = "having")
    internal val having = WhereScope(havingScope)
    internal val joins = linkedMapOf<String, Join>()
    internal val groupBy = mutableListOf<Expression<*>>()
    internal val order = mutableListOf<SortKey>()
    internal var distinct = false
    internal var seek: List<Any>? = null
    internal var limit: Int? = null
    internal var offset: Long? = null

    /** Inner join on [on]. Only for 1:1 and N:1: a 1:N join multiplies rows, so filter with `exists` instead. */
    fun join(table: Table<*>, on: WhereScope.() -> Unit) = addJoin("JOIN", table, on, ifUsed = false)

    /** [join], keeping the rows without a match. */
    fun leftJoin(table: Table<*>, on: WhereScope.() -> Unit) = addJoin("LEFT JOIN", table, on, ifUsed = false)

    /**
     * [leftJoin], written only when something else in the query reads [table]. For N:1 this gives the same rows
     * either way, so the join can be declared once instead of under the same `if` as every filter on it.
     */
    fun leftJoinIfUsed(table: Table<*>, on: WhereScope.() -> Unit) = addJoin("LEFT JOIN", table, on, ifUsed = true)

    /** Required conditions. Repeated calls add to the same `AND` group. */
    fun where(block: WhereScope.() -> Unit) = where.block()

    /** Optional conditions: a `null` or blank value leaves its condition out. */
    fun optional(block: OptionalScope.() -> Unit) = optional.block()

    /** `SELECT DISTINCT`. */
    fun distinct() {
        distinct = true
    }

    /** `GROUP BY`, once per query. */
    fun groupBy(vararg expressions: Expression<*>) {
        require(groupBy.isEmpty()) { "groupBy is called twice" }
        require(expressions.isNotEmpty()) { "groupBy needs an expression" }
        expressions.forEach { require(!it.isAggregate) { "GROUP BY the aggregate $it" } }
        groupBy += expressions
    }

    /** `HAVING`, with aggregates; needs [groupBy]. */
    fun having(block: WhereScope.() -> Unit) = having.block()

    /** `ORDER BY`, once per query. End with a unique key when paging, or rows can repeat or go missing. */
    fun orderBy(vararg keys: Sortable) = orderBy(keys.toList())

    /** [orderBy] for keys built at run time, e.g. by [SortFields.parse]. */
    fun orderBy(keys: List<Sortable>) {
        require(order.isEmpty()) { "orderBy is called twice" }
        require(keys.isNotEmpty()) { "orderBy needs a key" }
        order += keys.map { it.key() }
    }

    /**
     * Keyset paging: the rows after [values], the keys of the last row seen, in [orderBy] order.
     * All `null` means the first page.
     */
    fun seekAfter(vararg values: Any?) {
        if (values.all { it == null }) return
        require(values.none { it == null }) { "seekAfter needs every key or none: ${values.toList()}" }
        seek = values.map { requireNotNull(it) }
    }

    /** `FETCH FIRST rows ROWS ONLY`. Ask for one row more than the page to learn whether there is a next one. */
    fun limit(rows: Int) {
        require(rows > 0) { "limit must be positive, not $rows" }
        limit = rows
    }

    /** `OFFSET rows ROWS`. Oracle still reads the skipped rows: prefer [seekAfter] for deep pages. */
    fun offset(rows: Long) {
        require(rows >= 0) { "offset must not be negative, not $rows" }
        offset = rows
    }

    private fun addJoin(kind: String, table: Table<*>, on: WhereScope.() -> Unit, ifUsed: Boolean) {
        val alias = table.alias.lowercase()
        require(alias != root.alias.lowercase() && alias !in joins) { "Alias '${table.alias}' is joined twice" }
        joins[alias] = Join(kind, table, on, ifUsed)
    }
}

/** An immutable query: its SQL, its values, and the calls that run it. */
class Query<R : Any> internal constructor(
    private val target: KClass<R>,
    items: List<Selectable>,
    builder: SelectBuilder,
) {
    private val projection: List<Pair<Expression<*>, String>> = project(target, items)
    private val source: String
    private val countSource: String
    private val distinct = builder.distinct
    private val grouped = builder.groupBy.isNotEmpty()
    private val pageParams: Map<String, Bound>
    private val countBound: Map<String, Bound>

    /** What [toSql] binds, by parameter name. */
    val params: Map<String, Any?> get() = pageParams.mapValues { it.value.value }

    /** What [toCountSql] binds. */
    val countParams: Map<String, Any?> get() = countBound.mapValues { it.value.value }

    init {
        check(builder.having.predicates.isEmpty() || grouped) { "having needs groupBy" }
        val used = (projection.flatMap { it.first.aliases } + builder.scope.aliases + builder.havingScope.aliases +
            builder.groupBy.flatMap { it.aliases } + builder.order.flatMap { it.expression.aliases }).toMutableSet()
        val joins = joinsFor(builder, used)
        val known = setOf(builder.root.alias.lowercase()) + joins.map { it.first.table.alias.lowercase() }
        check(known.containsAll(used)) { "The query reads ${used - known}, which it does not join" }

        val filter = builder.where.predicates + builder.optional.predicates
        val groupSql = if (grouped) "GROUP BY ${builder.groupBy.joinToString { it.sql }}" else null
        val havingSql = builder.having.render().ifEmpty { null }?.let { "HAVING $it" }
        fun source(extra: String?) = lines(
            "FROM ${builder.root}",
            *joins.map { (join, on) -> "${join.kind} ${join.table} ON $on" }.toTypedArray(),
            (filter + listOfNotNull(extra)).joinToString(" AND ").ifEmpty { null }?.let { "WHERE $it" },
            groupSql,
            havingSql,
        )
        countSource = source(extra = null)
        countBound = builder.params.snapshot()
        source = lines(
            source(seekPredicate(builder)),
            builder.order.takeIf { it.isNotEmpty() }?.let { keys -> "ORDER BY ${keys.joinToString { it.sql }}" },
            paging(builder),
        )
        pageParams = builder.params.snapshot()
    }

    /** The query, as [list] runs it. */
    fun toSql(): String = lines("SELECT ${if (distinct) "DISTINCT " else ""}${projectionSql()}", source)

    /** Counts the rows of the same joins and filter, without order and paging. */
    fun toCountSql(): String = when {
        distinct -> lines("SELECT COUNT(*) FROM (", "SELECT DISTINCT ${projectionSql()}", countSource, ")")
        grouped -> lines("SELECT COUNT(*) FROM (", "SELECT 1", countSource, ")")
        else -> lines("SELECT COUNT(*)", countSource)
    }

    /** Binds the values of [toSql], for running it another way, e.g. as a stream. */
    fun bindTo(query: org.jdbi.v3.core.statement.Query): org.jdbi.v3.core.statement.Query = query.bindParams(pageParams)

    /** Binds the values of [toCountSql]. */
    fun bindCountTo(query: org.jdbi.v3.core.statement.Query): org.jdbi.v3.core.statement.Query =
        query.bindParams(countBound)

    /** Every row, mapped to [R] by JDBI's KotlinMapper. */
    fun list(handle: Handle): List<R> = bindTo(handle.createQuery(toSql())).map(KotlinMapper(target.java)).list()
        .map { target.java.cast(it) }

    /** Exactly one row, or an exception. */
    fun one(handle: Handle): R = list(handle).single()

    /** The first row, if any. */
    fun firstOrNull(handle: Handle): R? = list(handle).firstOrNull()

    /** One column of every row; it must be in the projection. A NULL comes back as `null`. */
    fun <T : Any> list(handle: Handle, expression: Expression<T>): List<T?> {
        val label = projection.firstOrNull { it.first === expression }?.second
            ?: throw IllegalArgumentException("$expression is not in the projection")
        return bindTo(handle.createQuery(toSql())).map { rs, ctx ->
            ctx.findColumnMapperFor(expression.type).orElseThrow { IllegalStateException("No mapper for $expression") }
                .map(rs, label, ctx)
        }.list()
    }

    /** The number of rows of [toCountSql]. */
    fun count(handle: Handle): Long =
        bindCountTo(handle.createQuery(toCountSql())).mapTo(Long::class.javaObjectType).one()

    private fun projectionSql() = projection.joinToString { (expression, label) ->
        if (expression is Col<*> && expression.name.equals(label, ignoreCase = true)) expression.sql
        else "${expression.sql} AS \"$label\""
    }

    private companion object {
        /** Each item with the label KotlinMapper needs to fill one constructor parameter of [target]. */
        fun project(target: KClass<*>, items: List<Selectable>): List<Pair<Expression<*>, String>> {
            require(items.isNotEmpty()) { "Nothing to select" }
            val parameters = requireNotNull(target.primaryConstructor) { "${target.simpleName} needs a constructor" }
                .parameters
            val matched = items.map { item ->
                val (expression, wanted) = when (item) {
                    is SelectItem -> item.expression to item.property
                    is Col<*> -> item to item.property?.name
                    is Aggregate<*> -> item to null
                }
                val parameter = parameters.firstOrNull { it.name == wanted }
                    ?: (expression as? Col<*>)?.let { col -> parameters.firstOrNull { labelOf(it) == col.name } }
                    ?: throw IllegalArgumentException(
                        "${target.simpleName} has no property for $expression: use .into(${target.simpleName}::...)",
                    )
                expression to parameter
            }
            val twice = matched.groupBy { it.second }.filterValues { it.size > 1 }.keys.map { it.name }
            require(twice.isEmpty()) { "${target.simpleName}.$twice would be filled twice" }
            val missing = parameters.filter { !it.isOptional } - matched.map { it.second }.toSet()
            require(missing.isEmpty()) {
                "${target.simpleName} needs ${missing.map(KParameter::name)}, which the projection does not select"
            }
            return matched.map { (expression, parameter) -> expression to labelOf(parameter) }
        }

        /** The joins to write, with their conditions: every plain join, and each `IfUsed` one that is read. */
        fun joinsFor(builder: SelectBuilder, used: MutableSet<String>): List<Pair<Join, String>> {
            val wanted = builder.joins.values.filter { !it.ifUsed }.toMutableSet()
            do {
                // A join's condition may read another optional join, which is then needed too.
                wanted.flatMap { aliasesOf(it) }.let(used::addAll)
                val more = builder.joins.values
                    .filter { it.ifUsed && it !in wanted && it.table.alias.lowercase() in used }
                wanted += more
            } while (more.isNotEmpty())
            return builder.joins.values.filter { it in wanted }.map { join ->
                val on = WhereScope(Scope(builder.params, used, clause = "join")).apply(join.on).render()
                require(on.isNotEmpty()) { "The join of ${join.table} has no condition" }
                join to on
            }
        }

        /** The aliases a join condition reads, found without binding its values. */
        private fun aliasesOf(join: Join): Set<String> =
            Scope(Params(), clause = "join").also { WhereScope(it).apply(join.on) }.aliases

        fun seekPredicate(builder: SelectBuilder): String? {
            val values = builder.seek ?: return null
            val keys = builder.order
            require(keys.size == values.size) { "seekAfter has ${values.size} values for ${keys.size} order keys" }
            check(builder.offset == null) { "seekAfter and offset do not go together" }
            val placeholders = keys.zip(values).map { (key, value) ->
                val expression = key.expression
                require(!expression.isAggregate && !(expression is Col<*> && expression.nullable)) {
                    "seekAfter cannot follow $expression: a key must be a column that is never NULL"
                }
                require(expression.type.isInstance(value)) {
                    "seekAfter got ${value::class.simpleName} for $expression"
                }
                builder.params.bind(expression, value)
            }
            fun after(i: Int) = "${keys[i].expression.sql} ${if (keys[i].descending) "<" else ">"} ${placeholders[i]}"
            fun equal(i: Int) = "${keys[i].expression.sql} = ${placeholders[i]}"
            val terms = keys.indices.map { i -> ((0 until i).map(::equal) + after(i)).joinToString(" AND ") }
            // The first condition alone is a range Oracle can seek to in an index on the keys.
            val first = "${keys[0].expression.sql} ${if (keys[0].descending) "<=" else ">="} ${placeholders[0]}"
            return terms.singleOrNull() ?: "$first AND (${terms.joinToString(" OR ") { "($it)" }})"
        }

        fun paging(builder: SelectBuilder): String? {
            val offset = builder.offset?.let {
                check(builder.order.isNotEmpty()) { "offset needs orderBy, or pages are in no particular order" }
                "OFFSET ${builder.params.bind(it, Long::class.javaObjectType, "offset")} ROWS"
            }
            val fetch = builder.limit?.let {
                val rows = builder.params.bind(it, Int::class.javaObjectType, "limit")
                "FETCH ${if (offset == null) "FIRST" else "NEXT"} $rows ROWS ONLY"
            }
            return listOfNotNull(offset, fetch).joinToString("\n").ifEmpty { null }
        }
    }
}
