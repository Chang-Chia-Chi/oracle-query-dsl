@file:Suppress("TooManyFunctions") // one function per SQL aggregate and sort direction

package persistence.sql

import java.math.BigDecimal
import kotlin.reflect.KProperty1

/** What a projection may list: an expression, or an expression sent [into] a property of the target class. */
sealed interface Selectable

/** What `orderBy` takes: an expression (ascending) or a [SortKey]. */
sealed interface Sortable

/** An aggregate function; allowed in the projection, `having` and `orderBy`, refused in `where`. */
class Aggregate<T : Any> internal constructor(
    override val sql: String,
    override val type: Class<T>,
    override val aliases: Set<String>,
) : Expression<T> {
    override val isAggregate get() = true

    override fun toString() = sql
}

private fun <T : Any> aggregate(function: String, of: Expression<*>, type: Class<T>): Aggregate<T> {
    require(!of.isAggregate) { "$function of the aggregate $of: Oracle does not nest them this way" }
    return Aggregate("$function(${of.sql})", type, of.aliases)
}

/** `COUNT(*)`. */
fun count(): Expression<Long> = Aggregate("COUNT(*)", Long::class.javaObjectType, emptySet())

/** `COUNT(DISTINCT expression)`. */
fun countDistinct(of: Expression<*>): Expression<Long> {
    require(!of.isAggregate) { "COUNT(DISTINCT) of the aggregate $of" }
    return Aggregate("COUNT(DISTINCT ${of.sql})", Long::class.javaObjectType, of.aliases)
}

/** `SUM(expression)`, of the same type: a sum of [Money] is [Money]. */
fun <T : Any> sum(of: Expression<T>): Expression<T> = aggregate("SUM", of, of.type)

/** `MIN(expression)`. */
fun <T : Any> min(of: Expression<T>): Expression<T> = aggregate("MIN", of, of.type)

/** `MAX(expression)`. */
fun <T : Any> max(of: Expression<T>): Expression<T> = aggregate("MAX", of, of.type)

/** `AVG(expression)`, always a [BigDecimal]: an average has more decimals than its inputs. */
fun avg(of: Expression<*>): Expression<BigDecimal> = aggregate("AVG", of, BigDecimal::class.java)

/** [expression] read into [property] of the target class, e.g. `count().into(RegionTotal::orders)`. */
class SelectItem internal constructor(
    internal val expression: Expression<*>,
    internal val property: String,
) : Selectable

/** Sends this expression to [property] of the target class, whatever its column is called. */
fun <T : Any> Expression<T>.into(property: KProperty1<*, T?>): SelectItem = SelectItem(this, property.name)

/** One key of an `ORDER BY`. */
class SortKey internal constructor(
    internal val expression: Expression<*>,
    internal val descending: Boolean,
    private val nulls: String? = null,
) : Sortable {
    /** `NULLS FIRST`. */
    fun nullsFirst() = SortKey(expression, descending, "NULLS FIRST")

    /** `NULLS LAST`. */
    fun nullsLast() = SortKey(expression, descending, "NULLS LAST")

    internal val sql get() = listOfNotNull(expression.sql, "DESC".takeIf { descending }, nulls).joinToString(" ")
}

/** Ascending. */
fun Expression<*>.asc() = SortKey(this, descending = false)

/** Descending. */
fun Expression<*>.desc() = SortKey(this, descending = true)

internal fun Sortable.key(): SortKey = when (this) {
    is SortKey -> this
    is Expression<*> -> asc()
}

/**
 * The sort orders a caller may ask for, by name: `"title,-created"` is title ascending, then created descending.
 * [tieBreaker], a unique key, is added at the end so that a page boundary never falls between equal rows.
 */
class SortFields(private val fields: Map<String, Expression<*>>, private val tieBreaker: Expression<*>) {
    init {
        require(fields.isNotEmpty()) { "No sort field" }
        fields.forEach { (name, expression) -> require(!expression.isAggregate) { "Sort field $name is an aggregate" } }
    }

    /**
     * Reads a sort parameter; `null` or blank gives [default]. An unknown or repeated name throws
     * [IllegalArgumentException] with a message fit for the caller.
     */
    fun parse(text: String?, default: List<SortKey> = emptyList()): List<SortKey> {
        val keys = if (text.isNullOrBlank()) default else text.split(',').map { it.trim() }.map { part ->
            val name = part.removePrefix("-")
            val field = fields[name] ?: throw IllegalArgumentException(
                "Unknown sort field '$name'; known: ${fields.keys.joinToString()}",
            )
            if (part.startsWith("-")) field.desc() else field.asc()
        }
        val names = keys.map { it.expression.sql }
        require(names.size == names.toSet().size) { "A sort field is given twice in '$text'" }
        return if (tieBreaker.sql in names) keys else keys + tieBreaker.asc()
    }
}

/** A [SortFields] from `"name" to column` pairs. */
fun sortFields(vararg fields: Pair<String, Expression<*>>, tieBreaker: Expression<*>) =
    SortFields(linkedMapOf(*fields), tieBreaker)
