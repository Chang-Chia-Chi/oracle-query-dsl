package app.persistence.query

import app.domain.OrderItem
import app.domain.OrderStatus
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.argument.NullArgument
import java.sql.Types
import java.time.LocalDateTime

/** Creates the tables of `db/orders.sql` afresh, dropping what an earlier run left behind. */
object OrdersSchema {
    val START: LocalDateTime = LocalDateTime.of(2026, 1, 1, 12, 0, 0, 123_456_000)

    fun recreate(jdbi: Jdbi) = jdbi.useHandle<Exception> { handle ->
        handle.execute("DROP TABLE IF EXISTS order_items PURGE")
        handle.execute("DROP TABLE IF EXISTS orders PURGE")
        handle.execute("DROP TABLE IF EXISTS customers PURGE")
        val ddl = checkNotNull(javaClass.getResource("/db/orders.sql")).readText()
        handle.createScript(ddl).execute()
    }

    fun customer(handle: Handle, id: Long, name: String, region: String) {
        handle.execute("INSERT INTO customers (id, name, region) VALUES (?, ?, ?)", id, name, region)
    }

    @Suppress("LongParameterList") // one argument per column, with defaults
    fun order(
        handle: Handle,
        id: Long,
        customerId: Long,
        status: OrderStatus,
        reference: String?,
        createdAt: LocalDateTime = START,
        items: List<OrderItem> = emptyList(),
    ) {
        // Oracle refuses the untyped null JDBI would send (ORA-17004).
        val typedReference = reference ?: NullArgument(Types.VARCHAR)
        handle.execute(
            "INSERT INTO orders (id, customer_id, status, reference, total, created_at) VALUES (?, ?, ?, ?, 10.5, ?)",
            id, customerId, status, typedReference, createdAt,
        )
        items.forEachIndexed { index, item ->
            handle.execute(
                "INSERT INTO order_items (order_id, line_no, sku, quantity) VALUES (?, ?, ?, ?)",
                id, index + 1, item.sku, item.quantity,
            )
        }
    }
}
