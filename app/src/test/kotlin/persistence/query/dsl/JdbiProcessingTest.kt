package persistence.query.dsl

import org.jdbi.v3.core.statement.ColonPrefixSqlParser
import org.jdbi.v3.core.statement.DefinedAttributeTemplateEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What reaches the driver. JDBI parses the SQL first, and a name it overlooks there is a filter that is lost. */
class JdbiProcessingTest {
    private val query = SelectQuery.from(o, "o.id, '<b>:x' AS label") {
        join(c, "c.id = o.customer_id AND c.region = ${bind("EU")}")
        where {
            likePrefix(o.reference, """a%b\c""")
            likeContains(c.name, "x_y")
            lt(o.total, 5.toBigDecimal())
            inList(o.id, listOf(1, 2))
            ne(o.status, Status.NEW)
            ifNotNull(9L) {
                val id = bind(it)
                "o.id < $id OR (o.id = $id AND o.reference = 'it''s :not <a> name')"
            }
        }
        orderBy(SampleSort.NEWEST)
        limit(3)
    }

    @Test
    fun `every placeholder survives JDBI, in order`() = withoutDatabase { handle ->
        val statement = query.bindTo(handle.createQuery(query.toSql()))
        val rendered = DefinedAttributeTemplateEngine().render(query.toSql(), statement.context)
        val parsed = ColonPrefixSqlParser().parse(rendered, statement.context)
        assertEquals(
            """
            SELECT o.id, '<b>:x' AS label
            FROM orders o
            JOIN customers c ON c.id = o.customer_id AND c.region = ?
            WHERE o.reference LIKE ? ESCAPE CHR(92) AND c.name LIKE ? ESCAPE CHR(92) AND o.total < ? AND o.id IN (?,?) AND o.status <> ? AND (o.id < ? OR (o.id = ? AND o.reference = 'it''s :not <a> name'))
            ORDER BY o.created_at DESC, o.id DESC
            FETCH FIRST ? ROWS ONLY
            """.trimIndent(),
            parsed.sql,
        )
        assertEquals(
            listOf("__qb_0", "__qb_1", "__qb_2", "__qb_3", "____qb_4_0", "____qb_4_1", "__qb_5") +
                listOf("__qb_6", "__qb_6", "__qb_7"),
            parsed.parameters.parameterNames,
        )
    }

    @Test
    fun `the count binds exactly the names it uses`() = withoutDatabase { handle ->
        val statement = query.bindCountTo(handle.createQuery(query.toCountSql()))
        val rendered = DefinedAttributeTemplateEngine().render(query.toCountSql(), statement.context)
        val used = ColonPrefixSqlParser().parse(rendered, statement.context).parameters.parameterNames.toSet()
        assertEquals(statement.boundNames(), used)
    }
}
