package persistence.sql

private const val MAX_IN_LIST = 1000
private val LIKE_SPECIAL = Regex("""[\\%_]""")

/** Keeps the functions of an outer block out of reach in a nested one: no `optional { }` inside `where { }`. */
@DslMarker
annotation class SqlDsl

/** What the condition blocks of one statement share. [clause] names the block in error messages. */
internal class Scope(
    val params: Params,
    val aliases: MutableSet<String> = mutableSetOf(),
    val allowAggregates: Boolean = false,
    val clause: String = "where",
)

/** The predicates of one `AND` or `OR` group; [WhereScope] and [OptionalScope] give them their types. */
abstract class Conditions internal constructor(internal val scope: Scope, private val isAnd: Boolean) {
    internal val predicates = mutableListOf<String>()
    private val equalColumns = mutableSetOf<String>()

    internal fun render(): String = predicates.joinToString(if (isAnd) " AND " else " OR ")

    internal fun use(expression: Expression<*>) {
        require(scope.allowAggregates || !expression.isAggregate) {
            "The aggregate $expression is not allowed in ${scope.clause} { }: use having { }"
        }
        scope.aliases += expression.aliases
    }

    /** A second `eq` on one column in an `AND` group can never be true; it counts even when the value is null. */
    internal fun checkEq(expression: Expression<*>) = require(!isAnd || equalColumns.add(expression.sql.lowercase())) {
        "Duplicate eq on $expression in one AND group: use isIn or an or { } group"
    }

    internal fun compare(expression: Expression<*>, operator: String, value: Any) {
        use(expression)
        predicates += "${expression.sql} $operator ${scope.params.bind(expression, value)}"
    }

    internal fun compare(left: Expression<*>, operator: String, right: Expression<*>) {
        use(left)
        use(right)
        predicates += "${left.sql} $operator ${right.sql}"
    }

    internal fun addBetween(expression: Expression<*>, from: Any, to: Any) {
        use(expression)
        val params = scope.params
        predicates += "${expression.sql} BETWEEN ${params.bind(expression, from)} AND ${params.bind(expression, to)}"
    }

    /** An empty `IN` matches nothing, an empty `NOT IN` filters nothing; lists are split at Oracle's 1,000. */
    internal fun addIn(expression: Expression<*>, values: Collection<*>, negate: Boolean) {
        require(null !in values) { "A null in the list for $expression: NULL never equals anything" }
        if (values.isEmpty()) {
            if (!negate) predicates += "1 = 0"
            return
        }
        use(expression)
        val operator = if (negate) "NOT IN" else "IN"
        val chunks = values.distinct().chunked(MAX_IN_LIST).map { chunk ->
            "${expression.sql} $operator (${chunk.joinToString { scope.params.bind(expression, it) }})"
        }
        predicates += chunks.singleOrNull() ?: chunks.joinToString(if (negate) " AND " else " OR ", "(", ")")
    }

    /** `%`, `_` and `\` in [value] are ordinary characters. */
    internal fun addLike(
        expression: Expression<String>,
        value: String,
        lead: String,
        trail: String,
        ignoreCase: Boolean,
    ) {
        use(expression)
        val escaped = value.replace(LIKE_SPECIAL) { "\\${it.value}" }
        val placeholder = scope.params.bind(expression, "$lead$escaped$trail")
        // CHR(92) is the backslash: JDBI would misread the literal '\'.
        predicates += if (ignoreCase) {
            "UPPER(${expression.sql}) LIKE UPPER($placeholder) ESCAPE CHR(92)"
        } else {
            "${expression.sql} LIKE $placeholder ESCAPE CHR(92)"
        }
    }

    internal fun addNullCheck(expression: Expression<*>, isNull: Boolean) {
        use(expression)
        predicates += "${expression.sql} IS ${if (isNull) "" else "NOT "}NULL"
    }

    /** Adds what [child] collects, in parentheses; an empty group is left out. */
    internal fun <C : Conditions> group(child: C, negate: Boolean, block: C.() -> Unit) {
        val sql = child.apply(block).render()
        if (sql.isNotEmpty()) predicates += if (negate) "NOT ($sql)" else "($sql)"
    }

    internal fun addRaw(sql: String) {
        requireRawSql(sql, "raw predicate")
        predicates += "(${fenced(sql)})"
    }
}

/** Required conditions: every value must be there, so a `T?` does not compile. */
@SqlDsl
@Suppress("TooManyFunctions") // one function per SQL operator is the point of the class
class WhereScope internal constructor(scope: Scope, isAnd: Boolean = true) : Conditions(scope, isAnd) {
    /** `this = value`. */
    infix fun <T : Any> Expression<T>.eq(value: T) = checkEq(this).also { compare(this, "=", value) }

    /** `this = other`, e.g. a join condition. */
    infix fun <T : Any> Expression<T>.eq(other: Expression<T>) = compare(this, "=", other)

    /** `this <> value`. As in SQL, a row whose value is NULL does not match. */
    infix fun <T : Any> Expression<T>.ne(value: T) = compare(this, "<>", value)

    /** `this <> other`. */
    infix fun <T : Any> Expression<T>.ne(other: Expression<T>) = compare(this, "<>", other)

    /** `this > value`. */
    infix fun <T : Any> Expression<T>.gt(value: T) = compare(this, ">", value)

    /** `this > other`. */
    infix fun <T : Any> Expression<T>.gt(other: Expression<T>) = compare(this, ">", other)

    /** `this >= value`. */
    infix fun <T : Any> Expression<T>.gte(value: T) = compare(this, ">=", value)

    /** `this >= other`. */
    infix fun <T : Any> Expression<T>.gte(other: Expression<T>) = compare(this, ">=", other)

    /** `this < value`. */
    infix fun <T : Any> Expression<T>.lt(value: T) = compare(this, "<", value)

    /** `this < other`. */
    infix fun <T : Any> Expression<T>.lt(other: Expression<T>) = compare(this, "<", other)

    /** `this <= value`. */
    infix fun <T : Any> Expression<T>.lte(value: T) = compare(this, "<=", value)

    /** `this <= other`. */
    infix fun <T : Any> Expression<T>.lte(other: Expression<T>) = compare(this, "<=", other)

    /** `this BETWEEN from AND to`, both ends included. */
    fun <T : Any> Expression<T>.between(from: T, to: T) = addBetween(this, from, to)

    /** `this IN (...)`; an empty collection matches no row. */
    infix fun <T : Any> Expression<T>.isIn(values: Collection<T>) = addIn(this, values, negate = false)

    /** `this NOT IN (...)`; an empty collection filters nothing. */
    infix fun <T : Any> Expression<T>.notIn(values: Collection<T>) = addIn(this, values, negate = true)

    /** `this IS NULL`. */
    fun Expression<*>.isNull() = addNullCheck(this, isNull = true)

    /** `this IS NOT NULL`. */
    fun Expression<*>.isNotNull() = addNullCheck(this, isNull = false)

    /** Starts with [value]; `%`, `_` and `\` are ordinary characters. */
    infix fun Expression<String>.startsWith(value: String) = addLike(this, pattern(value), "", "%", ignoreCase = false)

    /** Contains [value]. */
    infix fun Expression<String>.contains(value: String) = addLike(this, pattern(value), "%", "%", ignoreCase = false)

    /** Ends with [value]. */
    infix fun Expression<String>.endsWith(value: String) = addLike(this, pattern(value), "%", "", ignoreCase = false)

    /** [startsWith] ignoring case, through `UPPER()` on both sides: an index needs to be on `UPPER(column)`. */
    infix fun Expression<String>.startsWithIgnoreCase(value: String) = addLike(this, pattern(value), "", "%", true)

    /** [contains] ignoring case. */
    infix fun Expression<String>.containsIgnoreCase(value: String) = addLike(this, pattern(value), "%", "%", true)

    /** [endsWith] ignoring case. */
    infix fun Expression<String>.endsWithIgnoreCase(value: String) = addLike(this, pattern(value), "%", "", true)

    /** A nested `AND` group. */
    fun and(block: WhereScope.() -> Unit) = group(WhereScope(scope, isAnd = true), negate = false, block)

    /** A nested `OR` group. */
    fun or(block: WhereScope.() -> Unit) = group(WhereScope(scope, isAnd = false), negate = false, block)

    /** `NOT (...)` of an `AND` group. A row where the group is unknown because of a NULL is not selected either. */
    fun not(block: WhereScope.() -> Unit) = group(WhereScope(scope, isAnd = true), negate = true, block)

    /** `EXISTS (SELECT 1 FROM table WHERE ...)`: how to filter on a 1:N relation without multiplying rows. */
    fun exists(table: Table<*>, block: WhereScope.() -> Unit) = subquery("EXISTS", table, block)

    /** `NOT EXISTS (...)`. */
    fun notExists(table: Table<*>, block: WhereScope.() -> Unit) = subquery("NOT EXISTS", table, block)

    /** A trusted predicate, in parentheses. Put values in with [bind], never with `$`. */
    fun raw(sql: String) = addRaw(sql)

    /** Binds [value] and returns its placeholder, which [raw] may use more than once. */
    fun bind(value: Any): String {
        val type = if (value is Enum<*>) value.declaringJavaClass else value.javaClass
        return scope.params.bind(value, type, "bind()")
    }

    /** [bind] with the type of [expression], e.g. for a `Money` compared in raw SQL. */
    fun <T : Any> bind(expression: Expression<T>, value: T): String = scope.params.bind(expression, value)

    private fun pattern(value: String) = value.also { require(it.isNotBlank()) { "A blank pattern matches every row" } }

    private fun subquery(kind: String, table: Table<*>, block: WhereScope.() -> Unit) {
        val inner = Scope(scope.params, clause = scope.clause)
        val sql = WhereScope(inner).apply(block).render()
        scope.aliases += inner.aliases - table.alias.lowercase()
        predicates += "$kind (SELECT 1 FROM $table${if (sql.isEmpty()) "" else " WHERE $sql"})"
    }
}

/** Optional conditions, e.g. from a search form: `null`, and a blank string, leave the condition out. */
@SqlDsl
@Suppress("TooManyFunctions") // one function per SQL operator is the point of the class
class OptionalScope internal constructor(scope: Scope, isAnd: Boolean = true) : Conditions(scope, isAnd) {
    /** `this = value`. */
    infix fun <T : Any> Expression<T>.eq(value: T?) {
        checkEq(this)
        given(value)?.let { compare(this, "=", it) }
    }

    /** `this <> value`. */
    infix fun <T : Any> Expression<T>.ne(value: T?) = given(value)?.let { compare(this, "<>", it) }

    /** `this > value`. */
    infix fun <T : Any> Expression<T>.gt(value: T?) = given(value)?.let { compare(this, ">", it) }

    /** `this >= value`. */
    infix fun <T : Any> Expression<T>.gte(value: T?) = given(value)?.let { compare(this, ">=", it) }

    /** `this < value`. */
    infix fun <T : Any> Expression<T>.lt(value: T?) = given(value)?.let { compare(this, "<", it) }

    /** `this <= value`. */
    infix fun <T : Any> Expression<T>.lte(value: T?) = given(value)?.let { compare(this, "<=", it) }

    /** Both ends included; with one end missing, only the other applies. */
    fun <T : Any> Expression<T>.between(from: T?, to: T?) {
        val (low, high) = given(from) to given(to)
        when {
            low != null && high != null -> addBetween(this, low, high)
            low != null -> compare(this, ">=", low)
            high != null -> compare(this, "<=", high)
        }
    }

    /** `this IN (...)`: `null` leaves it out, an empty collection matches no row. */
    infix fun <T : Any> Expression<T>.isIn(values: Collection<T>?) = values?.let { addIn(this, it, negate = false) }

    /** `this NOT IN (...)`: `null` and an empty collection filter nothing. */
    infix fun <T : Any> Expression<T>.notIn(values: Collection<T>?) = values?.let { addIn(this, it, negate = true) }

    /** Starts with [value]; `%`, `_` and `\` are ordinary characters. */
    infix fun Expression<String>.startsWith(value: String?) = likeIfGiven(this, value, "", "%", ignoreCase = false)

    /** Contains [value]. */
    infix fun Expression<String>.contains(value: String?) = likeIfGiven(this, value, "%", "%", ignoreCase = false)

    /** Ends with [value]. */
    infix fun Expression<String>.endsWith(value: String?) = likeIfGiven(this, value, "%", "", ignoreCase = false)

    /** [startsWith] ignoring case. */
    infix fun Expression<String>.startsWithIgnoreCase(value: String?) =
        likeIfGiven(this, value, "", "%", ignoreCase = true)

    /** [contains] ignoring case. */
    infix fun Expression<String>.containsIgnoreCase(value: String?) =
        likeIfGiven(this, value, "%", "%", ignoreCase = true)

    /** [endsWith] ignoring case. */
    infix fun Expression<String>.endsWithIgnoreCase(value: String?) =
        likeIfGiven(this, value, "%", "", ignoreCase = true)

    /** A nested `AND` group; left out when nothing in it is given. */
    fun and(block: OptionalScope.() -> Unit) = group(OptionalScope(scope, isAnd = true), negate = false, block)

    /** A nested `OR` group; left out when nothing in it is given. */
    fun or(block: OptionalScope.() -> Unit) = group(OptionalScope(scope, isAnd = false), negate = false, block)

    /** `NOT (...)`; left out when nothing in it is given. */
    fun not(block: OptionalScope.() -> Unit) = group(OptionalScope(scope, isAnd = true), negate = true, block)

    /** Required conditions built from [value], when it is given: e.g. an `exists` on a 1:N relation. */
    fun <V : Any> whenPresent(value: V?, block: WhereScope.(V) -> Unit) {
        val given = given(value) ?: return
        group(WhereScope(scope), negate = false) { block(given) }
    }

    /** Required conditions, when [condition] holds. */
    fun whenTrue(condition: Boolean, block: WhereScope.() -> Unit) {
        if (condition) group(WhereScope(scope), negate = false, block)
    }

    private fun <T : Any> given(value: T?): T? = value?.takeUnless { it is String && it.isBlank() }

    private fun likeIfGiven(
        expression: Expression<String>,
        value: String?,
        lead: String,
        trail: String,
        ignoreCase: Boolean,
    ) {
        given(value)?.let { addLike(expression, it, lead, trail, ignoreCase) }
    }
}
