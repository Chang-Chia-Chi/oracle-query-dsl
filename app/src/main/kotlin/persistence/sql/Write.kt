package persistence.sql

import org.jdbi.v3.core.Handle

/** Inserts [row] into [table]; [block] can [Insert.exclude] an identity column or [Insert.set] one not in [R]. */
fun <R : Any> insert(table: Table<R>, row: R, block: Insert<R>.() -> Unit = {}) =
    Insert(table, listOf(row)).apply(block)

/** [insert] for many rows, sent as one JDBC batch. */
fun <R : Any> insertAll(table: Table<R>, rows: List<R>, block: Insert<R>.() -> Unit = {}) =
    Insert(table, rows).apply(block)

/** `UPDATE`; it needs a `where { }`, or [Filtered.allRows]. */
fun update(table: Table<*>, block: Update.() -> Unit) = Update(table).apply(block)

/** `DELETE`; it needs a `where { }`, or [Filtered.allRows]. */
fun delete(table: Table<*>, block: Delete.() -> Unit) = Delete(table).apply(block)

private fun checkWritable(table: Table<*>, column: Col<*>, value: Any?) {
    require(column.alias.equals(table.alias, ignoreCase = true)) { "$column is not a column of $table" }
    require(value != null || column.nullable) { "$column is not nullable" }
    require(value != "") { "\"\" for $column: Oracle stores it as NULL. Use null, or setNull" }
}

/** One `INSERT` statement for one or more rows of [R]. */
@SqlDsl
class Insert<R : Any> internal constructor(private val table: Table<R>, private val rows: List<R>) {
    private val excluded = mutableSetOf<Col<*>>()
    private val extra = linkedMapOf<Col<*>, Any?>()

    init {
        require(rows.isNotEmpty()) { "Nothing to insert into $table" }
    }

    /** Leaves [columns] out, e.g. an identity column whose value the database makes. */
    fun exclude(vararg columns: Col<*>) {
        columns.forEach { require(it.property != null) { "$it is not in the row class; just do not set it" } }
        excluded += columns
    }

    /** Writes [value] to [column], a column that is not in [R], in every row. */
    fun <T : Any> set(column: Col<T>, value: T?) {
        require(column.property == null) { "$column comes from the row; to write something else, change the row" }
        checkWritable(table, column, value)
        require(column !in extra) { "$column is set twice" }
        extra[column] = value
    }

    /** The statement, with one placeholder per column. */
    fun toSql(): String {
        val columns = columns()
        return lines(
            "INSERT INTO ${table.table} (${columns.joinToString { it.name }})",
            "VALUES (${columns.indices.joinToString { ":c$it" }})",
        )
    }

    /** Inserts the one row and returns the value the database gave [key], e.g. an identity id. */
    fun <K : Any> executeReturning(handle: Handle, key: Col<K>): K {
        val row = rows.singleOrNull() ?: throw IllegalStateException("executeReturning takes one row, not ${rows.size}")
        val statement = handle.createUpdate(toSql())
        values(row).forEach { (name, bound) -> statement.bindByType(name, bound.value, bound.type) }
        return statement.executeAndReturnGeneratedKeys(key.name).mapTo(key.type).one()
    }

    /** Inserts every row in one batch; returns the number of rows written. */
    fun execute(handle: Handle): Int {
        val batch = handle.prepareBatch(toSql())
        rows.forEach { row ->
            values(row).forEach { (name, bound) -> batch.bindByType(name, bound.value, bound.type) }
            batch.add()
        }
        return batch.execute().sum()
    }

    private fun rowColumns() = table.rowColumns().filter { it !in excluded }

    private fun columns() = rowColumns() + extra.keys

    @Suppress("UNCHECKED_CAST")
    private fun values(row: R): Map<String, Bound> {
        val fromRow = rowColumns().map { column ->
            val value = requireNotNull(column.property).get(row)
            checkWritable(table, column, value)
            column to value
        }
        return (fromRow + extra.toList()).mapIndexed { i, (column, value) -> "c$i" to Bound(value, column.type) }
            .toMap()
    }
}

/** What `UPDATE` and `DELETE` share: at least one required condition, or an explicit [allRows]. */
@SqlDsl
abstract class Filtered internal constructor(protected val table: Table<*>) {
    internal val params = Params()
    private val scope = Scope(params)
    private val where = WhereScope(scope)
    private val optional = OptionalScope(scope)
    private var allRows = false

    /** Required conditions; at least one is needed. */
    fun where(block: WhereScope.() -> Unit) = where.block()

    /** Optional conditions, in addition to the required ones: alone they could leave every row in. */
    fun optional(block: OptionalScope.() -> Unit) = optional.block()

    /** States that every row is meant. */
    fun allRows() {
        allRows = true
    }

    internal fun whereSql(): String? {
        check(where.predicates.isNotEmpty() || allRows) {
            "No required condition on $table: every row would change. Add where { }, or call allRows()"
        }
        val others = scope.aliases - table.alias.lowercase()
        check(others.isEmpty()) { "The condition reads $others; reach other tables with exists { }" }
        return (where.predicates + optional.predicates).joinToString(" AND ").ifEmpty { null }?.let { "WHERE $it" }
    }
}

/** One `UPDATE` of [table]. */
class Update internal constructor(table: Table<*>) : Filtered(table) {
    private val sets = linkedMapOf<String, String>()

    /** True when nothing is to change, e.g. every [setIfPresent] got `null`; [toSql] then throws. */
    val isEmpty get() = sets.isEmpty()

    /** `column = value`. */
    fun <T : Any> set(column: Col<T>, value: T) = put(column, value)

    /** `column = value` when [value] is given; `null` means "leave as it is", as in a partial update. */
    fun <T : Any> setIfPresent(column: Col<T>, value: T?) {
        if (value != null) put(column, value)
    }

    /** `column = NULL`; refused for a column that is not nullable. */
    fun setNull(column: Col<*>) = put(column, null)

    /** `column = sql`, trusted text such as `"${t.version} + 1"` or `"SYSTIMESTAMP"`. */
    fun setRaw(column: Col<*>, sql: String) {
        checkWritable(table, column, sql)
        requireRawSql(sql, "value of $column")
        add(column, fenced(sql))
    }

    /** The statement. */
    fun toSql(): String {
        check(sets.isNotEmpty()) { "Nothing to set on $table; check isEmpty first" }
        // Read first: whereSql checks the conditions, and the SET values are bound by then.
        val where = whereSql()
        return lines("UPDATE $table", "SET ${sets.entries.joinToString { "${it.key} = ${it.value}" }}", where)
    }

    /** Runs it; returns the number of rows changed. */
    fun execute(handle: Handle): Int = handle.createUpdate(toSql()).bindParams(params.snapshot()).execute()

    /** Runs it and fails unless exactly one row changed: with a version in `where`, a conflict throws. */
    fun executeOne(handle: Handle): Int =
        execute(handle).also { check(it == 1) { "Expected to change 1 row of $table, changed $it" } }

    private fun put(column: Col<*>, value: Any?) {
        checkWritable(table, column, value)
        add(column, params.bind(column, value))
    }

    private fun add(column: Col<*>, sql: String) =
        require(sets.putIfAbsent(column.sql, sql) == null) { "$column is set twice" }
}

/** One `DELETE` from [table]. */
class Delete internal constructor(table: Table<*>) : Filtered(table) {
    /** The statement. */
    fun toSql(): String = lines("DELETE FROM $table", whereSql())

    /** Runs it; returns the number of rows deleted. */
    fun execute(handle: Handle): Int = handle.createUpdate(toSql()).bindParams(params.snapshot()).execute()
}
