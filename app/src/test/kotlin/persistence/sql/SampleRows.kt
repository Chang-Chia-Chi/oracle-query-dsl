package persistence.sql

import money.Money
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.mapper.reflect.ColumnName
import java.lang.reflect.Proxy
import java.sql.Connection
import java.time.LocalDateTime

enum class Status { NEW, PAID, SHIPPED }

data class Order(
    val id: Long,
    val customerId: Long,
    val status: Status,
    @ColumnName("ref") val reference: String,
    val total: Money,
    val createdAt: LocalDateTime,
    val note: String?,
)

data class Customer(val id: Long, val name: String, val region: String?)

data class Item(val orderId: Long, val lineNo: Int, val sku: String, val quantity: Int)

class OrdersTable(alias: String) : Table<Order>("sql_orders", alias) {
    val id = col(Order::id)
    val customerId = col(Order::customerId)
    val status = col(Order::status)
    val reference = col(Order::reference)
    val total = col(Order::total)
    val createdAt = col(Order::createdAt)
    val note = col(Order::note)
    val tenantId = column<Long>("tenant_id")
}

class CustomersTable(alias: String) : Table<Customer>("sql_customers", alias) {
    val id = col(Customer::id)
    val name = col(Customer::name)
    val region = col(Customer::region)
}

class ItemsTable(alias: String) : Table<Item>("sql_items", alias) {
    val orderId = col(Item::orderId)
    val lineNo = col(Item::lineNo)
    val sku = col(Item::sku)
    val quantity = col(Item::quantity)
}

val o = OrdersTable("o")
val c = CustomersTable("c")
val i = ItemsTable("i")

/** A JDBI handle on a connection that does nothing: enough for JDBI to parse and bind a statement. */
internal fun withoutDatabase(block: (Handle) -> Unit) {
    val types = arrayOf<Class<*>>(Connection::class.java)
    val connection = Proxy.newProxyInstance(Connection::class.java.classLoader, types) { _, method, _ ->
        if (method.returnType == Boolean::class.javaPrimitiveType) false else null
    }
    Jdbi.create { connection as Connection }.installSqlDsl().open().use(block)
}
