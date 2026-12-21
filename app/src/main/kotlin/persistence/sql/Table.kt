package persistence.sql

import org.jdbi.v3.core.mapper.reflect.ColumnName
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KProperty1
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.primaryConstructor

private val TABLE_NAME = Regex("^[a-zA-Z_][a-zA-Z0-9_]*(\\.[a-zA-Z_][a-zA-Z0-9_]*)?$")
private val NAME = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")
private val CAMEL_HUMP = Regex("([a-z0-9])([A-Z])")

private fun requireName(kind: String, value: String, pattern: Regex = NAME) =
    require(pattern.matches(value)) { "Invalid $kind '$value': it must match ${pattern.pattern}" }

/** `ownerId` -> `owner_id`, the way JDBI matches a column to a property. */
internal fun snakeCase(name: String) = name.replace(CAMEL_HUMP, "$1_$2").lowercase()

/** The column label JDBI's KotlinMapper looks for to fill [parameter]. */
internal fun labelOf(parameter: KParameter): String =
    parameter.findAnnotation<ColumnName>()?.value ?: snakeCase(requireNotNull(parameter.name))

/** Something with SQL text and a Kotlin type: a column or an aggregate. Values compared with it bind as [type]. */
sealed interface Expression<T : Any> : Sortable, Selectable {
    val sql: String
    val type: Class<T>
    val isAggregate: Boolean

    /** Lower-case aliases of the tables this expression reads. */
    val aliases: Set<String>
}

/**
 * A column of one table alias. As text it is `alias.name`, so trusted SQL can write `"${t.id}"`.
 * Its type is never nullable, so filters keep their type check; [nullable] says whether NULL may be stored.
 * Not a data class: a copy with another alias would get past the join checks.
 */
class Col<T : Any> internal constructor(
    val alias: String,
    val name: String,
    override val type: Class<T>,
    val nullable: Boolean,
    /** The property of the row class this column fills, if any. */
    internal val property: KProperty1<Any, *>?,
) : Expression<T> {
    override val sql get() = "$alias.$name"
    override val isAggregate get() = false
    override val aliases get() = setOf(alias.lowercase())

    override fun toString() = sql
}

/**
 * A table seen through one alias, with the row class [R] its rows map to:
 * ```
 * data class Ticket(val id: Long, val ownerId: Long, @ColumnName("ttl") val title: String, val note: String?)
 *
 * class TicketsTable(alias: String) : Table<Ticket>("tickets", alias) {
 *     val id = col(Ticket::id)
 *     val ownerId = col(Ticket::ownerId)              // owner_id
 *     val title = col(Ticket::title)                  // ttl
 *     val note = col(Ticket::note)                    // nullable
 *     val tenantId = column<Long>("tenant_id")        // not in the row class
 * }
 * ```
 * As text it is `table alias`, so trusted SQL can write `"FROM $t"`.
 */
abstract class Table<R : Any>(val table: String, val alias: String) {
    private val byProperty = linkedMapOf<String, Col<*>>()

    /** [R], read from the subclass declaration `: Table<R>(...)`. */
    @Suppress("UNCHECKED_CAST")
    internal val rowType: KClass<R> by lazy {
        val declared = this::class.allSupertypes.first { it.classifier == Table::class }.arguments.single().type
        requireNotNull(declared?.classifier as? KClass<R>) { "${this::class.simpleName} must name its row class" }
    }

    private val parameters: List<KParameter> by lazy {
        requireNotNull(rowType.primaryConstructor) { "${rowType.simpleName} needs a primary constructor" }.parameters
    }

    init {
        requireName("table name", table, TABLE_NAME)
        requireName("alias", alias)
    }

    /** A column for a non-null property of [R]; its name and type come from the property. */
    protected fun <T : Any> col(property: KProperty1<R, T>): Col<T> = register(property, nullable = false)

    /** A column for a nullable property of [R]. */
    @JvmName("colNullable")
    protected fun <T : Any> col(property: KProperty1<R, T?>): Col<T> = register(property, nullable = true)

    /** A column that is not in [R], e.g. one that is only filtered on or written. */
    protected inline fun <reified T : Any> column(name: String, nullable: Boolean = false): Col<T> =
        column(name, nullable, T::class)

    /** [column] for callers that hold the type as a value. */
    protected fun <T : Any> column(name: String, nullable: Boolean, type: KClass<T>): Col<T> {
        requireName("column name", name)
        return Col(alias, name, type.javaObjectType, nullable, property = null)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> register(property: KProperty1<R, *>, nullable: Boolean): Col<T> {
        val parameter = parameters.singleOrNull { it.name == property.name }
            ?: error("${rowType.simpleName}.${property.name} is not a constructor parameter")
        val type = (property.returnType.classifier as KClass<T>).javaObjectType
        val name = labelOf(parameter)
        requireName("column name", name)
        check(property.name !in byProperty) {
            "${rowType.simpleName}.${property.name} has two columns in ${this::class.simpleName}"
        }
        return Col(alias, name, type, nullable, property as KProperty1<Any, *>).also { byProperty[property.name] = it }
    }

    /** Every column of [R], in constructor order. */
    internal fun rowColumns(): List<Col<*>> = parameters.map {
        byProperty[it.name] ?: error("${rowType.simpleName}.${it.name} has no column in ${this::class.simpleName}")
    }

    final override fun toString() = "$table $alias"
}
