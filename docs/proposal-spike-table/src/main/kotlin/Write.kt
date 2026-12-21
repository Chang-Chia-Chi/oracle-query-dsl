// Sketch of v2 writes: NOT production code, only enough to check the design on Oracle.
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.statement.SqlStatement

/** Binds with the column's type, so that a null keeps a SQL type. */
private fun <S : SqlStatement<S>> S.bindTyped(values: Map<String, Pair<Any?, Class<*>>>): S =
    apply { values.forEach { (name, v) -> bindByType(name, v.first, v.second) } }

private fun checkValue(col: Col<*>, value: Any?) {
    require(value != "") { "\"\" given for $col: Oracle stores it as NULL. Use null, or setNull" }
    require(value != null || col.nullable) { "$col is not nullable" }
}

/** Bound values of one statement, numbered like the query DSL does. */
class Params {
    val values = linkedMapOf<String, Pair<Any?, Class<*>>>()
    fun bind(col: Col<*>, value: Any?): String {
        checkValue(col, value)
        return ":w${values.size}".also { values[it.drop(1)] = value to col.type }
    }
}

@FilterDsl
class RequiredWhere(private val params: Params) {
    val predicates = mutableListOf<String>()
    infix fun <T : Any> Col<T>.eq(value: T) { predicates += "$this = ${params.bind(this, value)}" }
}

@FilterDsl
class OptionalWhere(private val params: Params) {
    val predicates = mutableListOf<String>()
    infix fun <T : Any> Col<T>.eq(value: T?) { if (value != null) predicates += "$this = ${params.bind(this, value)}" }
}

/** UPDATE and DELETE share the rule: at least one required filter, or an explicit allRows(). */
abstract class Filtered(protected val table: Table<*>) {
    protected val params = Params()
    private val required = RequiredWhere(params)
    private val optional = OptionalWhere(params)
    private var allRows = false
    fun where(block: RequiredWhere.() -> Unit) = required.block()
    fun optional(block: OptionalWhere.() -> Unit) = optional.block()
    fun allRows() { allRows = true }

    protected fun whereSql(): String {
        check(required.predicates.isNotEmpty() || allRows) {
            "No required filter on $table: every row would change. Add where { } or call allRows()"
        }
        val all = required.predicates + optional.predicates
        return if (all.isEmpty()) "" else "\nWHERE " + all.joinToString(" AND ")
    }
}

@FilterDsl
class Update(table: Table<*>) : Filtered(table) {
    private val sets = linkedMapOf<String, String>()
    val isEmpty get() = sets.isEmpty()

    fun <T : Any> set(col: Col<T>, value: T) = put(col, params.bind(col, value))
    fun <T : Any> setIfPresent(col: Col<T>, value: T?) { if (value != null) set(col, value) }
    fun setNull(col: Col<*>) = put(col, params.bind(col, null))
    /** Trusted SQL, e.g. `version + 1` or SYSTIMESTAMP. */
    fun setRaw(col: Col<*>, sql: String) = put(col, sql)

    private fun put(col: Col<*>, sql: String) {
        require(sets.putIfAbsent("$col", sql) == null) { "$col is set twice" }
    }

    fun toSql(): String {
        check(sets.isNotEmpty()) { "Nothing to set on $table; check isEmpty first" }
        return "UPDATE $table\nSET " + sets.entries.joinToString(", ") { "${it.key} = ${it.value}" } + whereSql()
    }
    fun execute(h: Handle): Int = h.createUpdate(toSql()).bindTyped(params.values).execute()
    /** For optimistic locking: anything but one row is a conflict. */
    fun executeOne(h: Handle) = execute(h).also { check(it == 1) { "Expected 1 row on $table, changed $it" } }
}

@FilterDsl
class Delete(table: Table<*>) : Filtered(table) {
    fun toSql() = "DELETE FROM $table" + whereSql()
    fun execute(h: Handle): Int = h.createUpdate(toSql()).bindTyped(params.values).execute()
}

fun update(table: Table<*>, block: Update.() -> Unit) = Update(table).apply(block)
fun delete(table: Table<*>, block: Delete.() -> Unit) = Delete(table).apply(block)

/** INSERT of one data class; [exclude] leaves out e.g. an identity id, [extra] adds columns not in the row class. */
class Insert<R : Any>(private val table: Table<R>, private val rows: List<R>) {
    private val excluded = mutableSetOf<Col<*>>()
    private val extra = linkedMapOf<Col<*>, Any?>()
    fun exclude(vararg cols: Col<*>) { excluded += cols }
    fun <T : Any> set(col: Col<T>, value: T) { checkValue(col, value); extra[col] = value }

    private fun columns() = table.rowColumns().filter { it !in excluded }
    fun toSql(): String {
        val cols = columns() + extra.keys
        return "INSERT INTO ${table.table} (${cols.joinToString { it.name }})\nVALUES (${cols.indices.joinToString { ":c$it" }})"
    }
    private fun values(row: R): Map<String, Pair<Any?, Class<*>>> {
        val cols = columns() + extra.keys
        val vals = columns().map { c -> c.valueOf!!(row).also { checkValue(c, it) } } + extra.values
        return cols.indices.associate { "c$it" to (vals[it] to cols[it].type) }
    }

    /** One row; returns the generated value of [key], e.g. an identity id. */
    fun <K : Any> executeReturning(h: Handle, key: Col<K>, type: Class<K>): K {
        val stmt = h.createUpdate(toSql())
        stmt.bindTyped(values(rows.single()))
        return stmt.executeAndReturnGeneratedKeys(key.name).mapTo(type).one()
    }
    fun execute(h: Handle): Int = executeAll(h).sum()
    /** Every row in one JDBC batch. */
    fun executeAll(h: Handle): IntArray {
        val batch = h.prepareBatch(toSql())
        rows.forEach { row -> values(row).forEach { (n, v) -> batch.bindByType(n, v.first, v.second) }; batch.add() }
        return batch.execute()
    }
}

fun <R : Any> insert(table: Table<R>, row: R, block: Insert<R>.() -> Unit = {}) = Insert(table, listOf(row)).apply(block)
fun <R : Any> insertAll(table: Table<R>, rows: List<R>, block: Insert<R>.() -> Unit = {}) = Insert(table, rows).apply(block)
