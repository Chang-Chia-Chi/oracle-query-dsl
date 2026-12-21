package persistence.sql

import money.Money
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class WriteTest {
    private val order = Order(0, 1, Status.NEW, "R-1", Money.of("1"), LocalDateTime.of(2026, 1, 1, 0, 0), null)

    @Test
    fun `insert writes the row class, without excluded columns, plus the columns set apart`() {
        val insert = insert(o, order) {
            exclude(o.id)
            set(o.tenantId, 7L)
        }
        assertEquals(
            "INSERT INTO sql_orders (customer_id, status, ref, total, created_at, note, tenant_id)\n" +
                "VALUES (:c0, :c1, :c2, :c3, :c4, :c5, :c6)",
            insert.toSql(),
        )
    }

    @Test
    fun `insert refuses what Oracle would store wrongly or not at all`() {
        assertThrows(IllegalArgumentException::class.java) { insert(o, order) { set(o.id, 1L) } }
        assertThrows(IllegalArgumentException::class.java) { insert(o, order) { exclude(o.tenantId) } }
        assertThrows(IllegalArgumentException::class.java) { insert(o, order) { set(c.region, "EU") } }
        assertThrows(IllegalArgumentException::class.java) { insert(o, order) { set(o.tenantId, null) } }
        assertThrows(IllegalArgumentException::class.java) {
            insert(o, order) { set(o.tenantId, 1L); set(o.tenantId, 2L) }
        }
        assertThrows(IllegalArgumentException::class.java) { insertAll(o, emptyList()) }
    }

    @Test
    fun `update sets, skips what is absent, and needs a required condition`() {
        val update = update(o) {
            set(o.status, Status.PAID)
            setIfPresent(o.note, null)
            setIfPresent(o.reference, "R-2")
            setRaw(o.createdAt, "SYSTIMESTAMP")
            where { o.id eq 1L }
            optional { o.customerId eq null }
        }
        assertEquals(
            "UPDATE sql_orders o\nSET o.status = :__qb_0, o.ref = :__qb_1, o.created_at = SYSTIMESTAMP\n" +
                "WHERE o.id = :__qb_2",
            update.toSql(),
        )
        assertEquals(
            "UPDATE sql_orders o\nSET o.note = :__qb_0\nWHERE o.id = :__qb_1",
            update(o) { setNull(o.note); where { o.id eq 1L } }.toSql(),
        )
    }

    @Test
    fun `an update or delete that could reach every row is refused unless it says so`() {
        val noWhere = assertThrows(IllegalStateException::class.java) { update(o) { set(o.note, "x") }.toSql() }
        assertEquals(
            "No required condition on sql_orders o: every row would change. Add where { }, or call allRows()",
            noWhere.message,
        )
        assertThrows(IllegalStateException::class.java) {
            update(o) { set(o.note, "x"); optional { o.id eq 1L } }.toSql()
        }
        assertThrows(IllegalStateException::class.java) { delete(o) { optional { o.id eq null } }.toSql() }
        assertEquals("DELETE FROM sql_orders o", delete(o) { allRows() }.toSql())
        assertEquals("UPDATE sql_orders o\nSET o.note = :__qb_0", update(o) { set(o.note, "x"); allRows() }.toSql())
    }

    @Test
    fun `update refuses null in a NOT NULL column, a column set twice, nothing to set and other tables`() {
        assertThrows(IllegalArgumentException::class.java) { update(o) { setNull(o.reference) } }
        assertThrows(IllegalArgumentException::class.java) { update(o) { set(o.note, "a"); set(o.note, "b") } }
        assertThrows(IllegalArgumentException::class.java) { update(o) { set(c.name, "x") } }
        assertThrows(IllegalArgumentException::class.java) { update(o) { set(o.note, "") } }
        val nothing = update(o) { setIfPresent(o.note, null); where { o.id eq 1L } }
        assertTrue(nothing.isEmpty)
        assertThrows(IllegalStateException::class.java) { nothing.toSql() }
        assertThrows(IllegalStateException::class.java) {
            update(o) { set(o.note, "x"); where { c.id eq 1L } }.toSql()
        }
    }

    @Test
    fun `delete reaches other tables through exists`() {
        assertEquals(
            "DELETE FROM sql_orders o\nWHERE NOT EXISTS (SELECT 1 FROM sql_items i WHERE i.order_id = o.id)",
            delete(o) { where { notExists(i) { i.orderId eq o.id } } }.toSql(),
        )
    }
}
