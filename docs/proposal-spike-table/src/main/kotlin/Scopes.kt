// Can the compiler tell a required filter from an optional one? Signatures only, rendering kept trivial.
@DslMarker annotation class FilterDsl

@FilterDsl
class WhereScope {
    val sql = mutableListOf<String>()
    /** Required: the value type is non-null, so a `T?` does not compile. A null that slips in from Java throws. */
    infix fun <T : Any> Col<T>.eq(value: T) {
        sql += "$this = ${requireNotNull(value) { "required filter on $this got null" }}"
    }
}

@FilterDsl
class OptionalScope {
    val sql = mutableListOf<String>()
    /** Optional: null skips. */
    infix fun <T : Any> Col<T>.eq(value: T?) {
        if (value != null) sql += "$this = $value"
    }
}

@FilterDsl
class FilterQuery {
    val where = WhereScope()
    val optional = OptionalScope()
    fun where(block: WhereScope.() -> Unit) = where.block()
    fun optional(block: OptionalScope.() -> Unit) = optional.block()
    fun render() = (where.sql + optional.sql).joinToString(" AND ")
}

fun filter(block: FilterQuery.() -> Unit) = FilterQuery().apply(block).render()

fun scopesDemo() {
    val tenant = 7L
    val status: Status? = null
    val note: String? = "x"
    println(filter {
        where {
            t.tenantId eq tenant          // Long column, Long value
            t.note eq "fixed"             // nullable column, non-null value
        }
        optional {
            t.status eq status            // null: skipped
            t.note eq note                // nullable column, nullable value
            t.ownerId eq 3L
        }
    })
    // A Java method returns a platform type: the compiler cannot see the null, so the required filter throws.
    println(runCatching { filter { where { t.title eq System.getProperty("no.such.property") } } }.exceptionOrNull())
}
