package persistence.query.dsl

private val IDENTIFIER = Regex("^[a-zA-Z_][a-zA-Z0-9_.]*$")

private fun requireIdentifier(kind: String, value: String) =
    require(IDENTIFIER.matches(value)) { "Invalid $kind '$value': it must match ${IDENTIFIER.pattern}" }

/** A column of [table]. [serialize] turns a Kotlin value into what JDBI binds, e.g. an enum into its stored string. */
data class Column<T : Any>(
    val table: String,
    val name: String,
    val serialize: (T) -> Any = { it },
) {
    init {
        requireIdentifier("table name", table)
        requireIdentifier("column name", name)
    }
}

/** A [column] seen through one table alias. As text it is `alias.name`, so raw fragments can write `"${o.id}"`. */
data class BoundColumn<T : Any>(
    val alias: String,
    val column: Column<T>,
) {
    init {
        requireIdentifier("alias", alias)
    }

    /** `alias.name`. */
    val qualifiedName: String get() = "$alias.${column.name}"

    override fun toString(): String = qualifiedName
}

/**
 * Base of every table definition. Columns are members of the subclass, so another table's column does not compile:
 * ```
 * class OrdersTable private constructor(alias: String) : TableAlias("orders", alias) {
 *     val id = column<Long>("id")
 *     companion object { fun asAlias(alias: String) = OrdersTable(alias) }
 * }
 * ```
 * As text it is `table alias`, so raw fragments can write `"FROM $i"`.
 */
abstract class TableAlias(
    val table: String,
    val alias: String,
) {
    init {
        requireIdentifier("table name", table)
        requireIdentifier("alias", alias)
    }

    /** Defines one column; pass [serialize] when the database stores something else than the Kotlin value. */
    protected fun <T : Any> column(
        name: String,
        serialize: (T) -> Any = { it },
    ): BoundColumn<T> = BoundColumn(alias, Column(table, name, serialize))

    final override fun toString(): String = "$table $alias"
}
