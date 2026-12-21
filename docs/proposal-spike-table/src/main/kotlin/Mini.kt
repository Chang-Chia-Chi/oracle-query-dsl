// Minimal sketch of the v2 table definition: NOT production code, only enough to check the idea.
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.kotlin.KotlinMapper
import org.jdbi.v3.core.mapper.reflect.ColumnName
import kotlin.reflect.KClass
import kotlin.reflect.KProperty1
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.primaryConstructor

class Col<T>(
    val alias: String,
    val name: String,
    val property: String,
    val nullable: Boolean = false,
    /** The Kotlin type, so that a null is bound with a SQL type: Oracle rejects an untyped null. */
    val type: Class<*> = Any::class.java,
    /** Reads this column's value out of a row object; null for columns that are not in the row class. */
    val valueOf: ((Any) -> Any?)? = null,
) {
    override fun toString() = "$alias.$name"
}

abstract class Table<R : Any>(val table: String, val alias: String, private val row: KClass<R>) {
    private val byProperty = linkedMapOf<String, Col<*>>()
    private val params = requireNotNull(row.primaryConstructor) { "$row needs a primary constructor" }.parameters

    /** A column taken from a non-null property of the row class: its name and type come from there. */
    protected fun <T : Any> col(property: KProperty1<R, T>): Col<T> = register(property, nullable = false)

    /** The same for a nullable property: the column type stays non-null, so filters keep their type check. */
    @JvmName("colNullable")
    protected fun <T : Any> col(property: KProperty1<R, T?>): Col<T> = register(property, nullable = true)

    private fun <T : Any> register(property: KProperty1<R, *>, nullable: Boolean): Col<T> {
        val param = params.single { it.name == property.name }
        val name = param.findAnnotation<ColumnName>()?.value ?: property.name.toSnakeCase()
        @Suppress("UNCHECKED_CAST")
        val read = { row: Any -> (property as KProperty1<Any, *>).get(row) }
        val type = (property.returnType.classifier as KClass<*>).javaObjectType
        return Col<T>(alias, name, property.name, nullable, type, read).also { byProperty[property.name] = it }
    }

    /** A column that is not in the row class, e.g. one only used to filter. */
    protected inline fun <reified T : Any> column(name: String, nullable: Boolean = false): Col<T> =
        column(name, nullable, T::class)

    protected fun <T : Any> column(name: String, nullable: Boolean, type: KClass<T>): Col<T> =
        Col(alias, name, name.toSnakeCase(), nullable, type.javaObjectType)

    /** Every column of the row class, in constructor order; fails if the table forgot one. */
    fun rowColumns(): List<Col<*>> = params.map {
        byProperty[it.name] ?: error("${row.simpleName}.${it.name} has no column in ${this::class.simpleName}")
    }

    override fun toString() = "$table $alias"
}

private fun String.toSnakeCase() = replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()

class Query<R : Any>(private val target: KClass<R>, private val columns: List<Col<*>>, private val from: String) {
    private val joins = mutableListOf<String>()
    private val where = mutableListOf<String>()
    private val params = linkedMapOf<String, Any?>()

    /** Each selected column with the label the target's KotlinMapper expects: matched by property name. */
    private val labelled: List<Pair<Col<*>, String>>

    init {
        val params = target.primaryConstructor!!.parameters
        labelled = columns.map { col ->
            val param = params.firstOrNull { it.name == col.property || it.name!!.toSnakeCase() == col.property }
                ?: error("${target.simpleName} has no property for $col")
            col to (param.findAnnotation<ColumnName>()?.value ?: param.name!!.toSnakeCase())
        }
        val dup = labelled.groupBy { it.second.lowercase() }.filter { it.value.size > 1 }.keys
        require(dup.isEmpty()) { "Projection labels $dup appear twice" }
        val missing = params.filter { !it.isOptional && it.name !in labelled.map { l -> l.first.property } }
            .map { it.name }
        require(missing.isEmpty()) { "${target.simpleName} needs $missing, which the projection does not select" }
    }

    fun join(table: Table<*>, on: String) = apply { joins += "JOIN $table ON $on" }
    infix fun <T : Any> Col<T>.eq(value: T?) {
        if (value == null) return
        val p = "p${params.size}"; params[p] = value; where += "$this = :$p"
    }
    fun optional(block: Query<R>.() -> Unit) = apply { block() }

    fun toSql(): String {
        val select = labelled.joinToString { (c, label) -> if (label.equals(c.name, true)) "$c" else "$c AS $label" }
        return (listOf("SELECT $select", "FROM $from") + joins +
            listOfNotNull(where.takeIf { it.isNotEmpty() }?.joinToString(" AND ", "WHERE "))).joinToString("\n")
    }

    fun list(handle: Handle): List<R> =
        handle.createQuery(toSql()).bindMap(params).map(KotlinMapper(target.java)).list().map { target.java.cast(it) }
}

inline fun <reified R : Any> select(table: Table<R>) = Query(R::class, table.rowColumns(), table.toString())
inline fun <reified R : Any> selectInto(from: Table<*>, vararg columns: Col<*>) = Query(R::class, columns.toList(), from.toString())
