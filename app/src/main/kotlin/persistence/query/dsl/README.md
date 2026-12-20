# Oracle query DSL

Dynamic `WHERE`, conditional `JOIN`, keyset and count for Oracle, on top of JDBI. Reads only.

## Install

Copy this folder to `src/main/kotlin/persistence/query/dsl/`. It needs `org.jdbi:jdbi3-core` and nothing else
(tried with Kotlin 2.0.21 to 2.5.0, JDBI 3.12 to 3.56).

Optional:
- the golden tests: `src/test/kotlin/persistence/query/dsl/` (JUnit Jupiter, no database);
- the guardrails: the `detekt-rules/` module, and `src/test/kotlin/architecture/` (ArchUnit).

## Example

```kotlin
import org.jdbi.v3.core.Jdbi
import persistence.query.dsl.OrderSort
import persistence.query.dsl.SelectQuery
import persistence.query.dsl.TableAlias

enum class Status { OPEN, CLOSED }

class TicketsTable private constructor(alias: String) : TableAlias("tickets", alias) {
    val id = column<Long>("id")
    val ownerId = column<Long>("owner_id")
    val status = column<Status>("status") { it.name } // Kotlin value -> database value
    val title = column<String>("title")

    companion object {
        fun asAlias(alias: String) = TicketsTable(alias)
    }
}

class PeopleTable private constructor(alias: String) : TableAlias("people", alias) {
    val id = column<Long>("id")
    val team = column<String>("team")

    companion object {
        fun asAlias(alias: String) = PeopleTable(alias)
    }
}

private val t = TicketsTable.asAlias("t")
private val p = PeopleTable.asAlias("p")

enum class TicketSort(override val orderBySql: String) : OrderSort {
    NEWEST("${t.id} DESC"),
    OLDEST("${t.id}"),
}

class TicketRepository(private val jdbi: Jdbi) {
    private fun tickets(visibleOwners: Set<Long>?, title: String?, team: String?, tag: String?, beforeId: Long?) =
        SelectQuery.from(t, "${t.id}, ${t.title}") {
            if (!team.isNullOrBlank()) join(p, "${p.id} = ${t.ownerId}")
            where {
                inList(t.ownerId, visibleOwners) // null: no filter, empty: no rows
                eq(t.status, Status.OPEN)
                likeContains(t.title, title)
                eqIfNotBlank(p.team, team)
                ifNotNull(tag) { "EXISTS (SELECT 1 FROM tags g WHERE g.ticket_id = ${t.id} AND g.name = ${bind(it)})" }
                lt(t.id, beforeId) // keyset
            }
            orderBy(TicketSort.NEWEST)
            limit(21)
        }

    fun titles(owners: Set<Long>?, title: String?, team: String?, tag: String?, beforeId: Long?): List<String> {
        val query = tickets(owners, title, team, tag, beforeId)
        return jdbi.withHandle<List<String>, Exception> { handle ->
            query.bindTo(handle.createQuery(query.toSql())).map { rs, _ -> rs.getString("title") }.list()
        }
    }

    fun count(owners: Set<Long>?, title: String?, team: String?, tag: String?): Long {
        val query = tickets(owners, title, team, tag, beforeId = null)
        return jdbi.withHandle<Long, Exception> { handle ->
            query.bindCountTo(handle.createQuery(query.toCountSql())).mapTo(Long::class.javaObjectType).one()
        }
    }
}
```

## Rules that may surprise you

- `null` skips a predicate. `inList(x, emptyList())` matches **nothing**; `notInList(x, emptyList())` filters nothing.
- `""` throws, because Oracle stores it as `NULL`. Use `eqIfNotBlank` for form input, or `isNull`.
- A second `eq` on one column in the same `AND` group throws, even if one value is `null`.
- Filtering on a table that the query did not join throws. Give the `join` the same condition as the filter.
- `join` is for 1:1 and N:1. Filter a 1:N relation with `EXISTS`, or rows multiply and pages and counts are wrong.
- One alias is one join: the same join again is ignored, a different one throws. To repeat a join that binds a value,
  call `bind` once and reuse the placeholder.
- Names starting with `__qb_` are reserved, and one statement takes one DSL object.
- JDBI reads `\'` as an escaped quote, so `ESCAPE '\'` loses the parameters after it. The DSL writes `ESCAPE CHR(92)`,
  the same character, and refuses `\'` in your raw predicates and join conditions. Avoid it in plain JDBI SQL too.
- Oracle pads a `CHAR` column, and a bound value must have the same padding: `column<String>("code") { it.padEnd(5) }`.
- The projection, `join` conditions, sort SQL and raw predicates are trusted text. Put values in with `bind`, never `$`.

## Raw SQL

Inside a filter, use `ifNotNull` / `ifTrue` with `bind(value)`, or `bind(column, value)` for a value that
needs the column's conversion, such as an enum. For locks, batch deletes, CTEs and LOB streaming, write plain
JDBI SQL. A dynamic filter still fits in:

```kotlin
val filter = WhereClause.build { eqIfNotBlank(t.title, title) }
filter.bindTo(
    handle.createQuery("SELECT t.id FROM tickets t WHERE t.owner_id = :owner ${filter.toAndSql()} FOR UPDATE SKIP LOCKED")
        .bind("owner", owner),
)
```
