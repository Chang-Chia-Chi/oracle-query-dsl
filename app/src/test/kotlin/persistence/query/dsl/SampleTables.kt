package persistence.query.dsl

import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.statement.SqlStatement
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.sql.Connection
import java.time.LocalDateTime

internal enum class Status { NEW, PAID }

internal class OrdersTable private constructor(alias: String) : TableAlias("orders", alias) {
    val id = column<Long>("id")
    val customerId = column<Long>("customer_id")
    val status = column<Status>("status") { it.name }
    val reference = column<String>("reference")
    val total = column<BigDecimal>("total")
    val createdAt = column<LocalDateTime>("created_at")

    companion object {
        fun asAlias(alias: String) = OrdersTable(alias)
    }
}

internal class CustomersTable private constructor(alias: String) : TableAlias("customers", alias) {
    val name = column<String>("name")

    companion object {
        fun asAlias(alias: String) = CustomersTable(alias)
    }
}

internal enum class SampleSort(override val orderBySql: String) : OrderSort { NEWEST("o.created_at DESC, o.id DESC") }

internal val o = OrdersTable.asAlias("o")
internal val c = CustomersTable.asAlias("c")

/** A real JDBI handle on a connection that does nothing: enough to see what gets bound, without a database. */
internal fun withoutDatabase(block: (Handle) -> Unit) {
    val types = arrayOf<Class<*>>(Connection::class.java)
    val connection = Proxy.newProxyInstance(Connection::class.java.classLoader, types) { _, method, _ ->
        if (method.returnType == Boolean::class.javaPrimitiveType) false else null
    }
    Jdbi.create { connection as Connection }.open().use(block)
}

/** The bound names; JDBI turns the list `x` into `__x_0`, `__x_1` and so on. */
@Suppress("DEPRECATION") // JDBI has no other way to see what was bound
internal fun SqlStatement<*>.boundNames(): Set<String> = context.binding.names.toSet()
