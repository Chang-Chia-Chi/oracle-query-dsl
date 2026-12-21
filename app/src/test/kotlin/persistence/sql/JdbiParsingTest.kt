package persistence.sql

import money.Money
import org.jdbi.v3.core.statement.ColonPrefixSqlParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What JDBI makes of the SQL. A name it overlooks is a filter that is lost; one too many is an error at run time. */
class JdbiParsingTest {
    private val query = selectFrom(o) {
        leftJoinIfUsed(c) { c.id eq o.customerId; c.region ne "X" }
        where {
            o.reference startsWith """a%b\c"""
            raw("o.ref <> 'it''s :not <a> name'")
        }
        optional {
            c.name containsIgnoreCase "x_y"
            o.total lt Money.of("5")
            o.id isIn listOf(1L, 2L)
            whenPresent(Status.NEW) { o.status ne it }
        }
        orderBy(o.createdAt.desc(), o.id.desc())
        seekAfter(java.time.LocalDateTime.of(2026, 1, 1, 0, 0), 9L)
        limit(3)
    }

    private fun namesJdbiSees(sql: String) = withHandle { handle ->
        ColonPrefixSqlParser().parse(sql, handle.createQuery(sql).context).parameters.parameterNames.toSet()
    }

    private fun <T> withHandle(block: (org.jdbi.v3.core.Handle) -> T): T {
        var result: T? = null
        withoutDatabase { result = block(it) }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    @Test
    fun `the page binds exactly the names JDBI finds in it`() {
        assertEquals(query.params.keys, namesJdbiSees(query.toSql()))
        assertEquals(10, query.params.size) // join 1, where 1, optional 5, seek 2, limit 1
    }

    @Test
    fun `the count binds exactly the names JDBI finds in it`() {
        assertEquals(query.countParams.keys, namesJdbiSees(query.toCountSql()))
    }

    @Test
    fun `bindTo binds by type, so a null keeps its SQL type`() = withoutDatabase { handle ->
        val update = update(o) { setNull(o.note); where { o.id eq 1L } }
        val statement = handle.createUpdate(update.toSql())
        // Binding is what the driver would refuse without a type (ORA-17004); here it must not throw.
        statement.bindParams(update.params.snapshot())
        assertEquals(setOf("__qb_0", "__qb_1"), namesJdbiSees(update.toSql()))
    }
}
