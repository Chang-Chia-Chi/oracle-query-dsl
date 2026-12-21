# Oracle SQL DSL (v2)

Type-checked `SELECT`, `INSERT`, `UPDATE` and `DELETE` for Oracle, on top of JDBI. Rows are plain data classes; a
table is derived from its data class, so a column cannot name a property that does not exist or compare to a value of
another type. It is a query builder, not an ORM: no sessions, no lazy loading, no dirty checking. You see the SQL
(`toSql()`), and JDBI runs it.

Why it exists, and what was compared before writing it: [`docs/proposal-api-v2.md`](../../../../../../docs/proposal-api-v2.md).
v1 (`persistence/query/dsl/`) stays as it is; both can live in one project.

## Install

Copy this folder to `src/main/kotlin/persistence/sql/`, and [`money/`](../../money/Money.kt) to
`src/main/kotlin/money/`: `Money` is a domain type, so it lives outside the persistence layer. This folder needs:

- `org.jdbi:jdbi3-core` and `org.jdbi:jdbi3-kotlin` (rows are read with `KotlinMapper`);
- `org.jetbrains.kotlin:kotlin-reflect` (a table reads its data class's constructor).

Then call `installSqlDsl()` once where the `Jdbi` is made: it teaches JDBI to read and bind `Money`.

Optional: the tests in `src/test/kotlin/persistence/sql/` (golden SQL without a database, and `SqlOnOracleTest`
against Oracle 23), and the guardrails in `detekt-rules/` and `src/test/kotlin/architecture/`.

## Reading

```kotlin
import money.Money
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.mapper.reflect.ColumnName
import persistence.sql.Table
import persistence.sql.count
import persistence.sql.desc
import persistence.sql.into
import persistence.sql.installSqlDsl
import persistence.sql.selectFrom
import persistence.sql.selectInto
import persistence.sql.sortFields
import persistence.sql.sum
import java.time.LocalDateTime

enum class Status { OPEN, CLOSED }

// One data class per row: the same class JDBI maps the row into.
data class Ticket(
    val id: Long,
    val ownerId: Long,
    val status: Status,
    @ColumnName("subject") val title: String, // the column has another name than the property
    val price: Money,
    val createdAt: LocalDateTime,
    val closedAt: LocalDateTime?,
)

data class Person(val id: Long, val name: String, val team: String?)

// The table: one line per column, checked against the data class.
class TicketsTable(alias: String) : Table<Ticket>("tickets", alias) {
    val id = col(Ticket::id)
    val ownerId = col(Ticket::ownerId)
    val status = col(Ticket::status)
    val title = col(Ticket::title)
    val price = col(Ticket::price)
    val createdAt = col(Ticket::createdAt)
    val closedAt = col(Ticket::closedAt)
    val tenantId = column<Long>("tenant_id") // a column the data class does not hold
}

class PeopleTable(alias: String) : Table<Person>("people", alias) {
    val id = col(Person::id)
    val name = col(Person::name)
    val team = col(Person::team)
}

val t = TicketsTable("t")
val p = PeopleTable("p")

// A result that is not one table's row: properties are matched by name.
data class TicketLine(val id: Long, val title: String, val name: String)
data class TeamTotal(val team: String?, val tickets: Long, val total: Money)

data class Search(
    val tenant: Long,
    val status: Status?,
    val title: String?,
    val team: String?,
    val sort: String?,
    val after: Ticket?,
)

private val sorts = sortFields("price" to t.price, "created" to t.createdAt, tieBreaker = t.id)

class TicketRepository(jdbi: Jdbi) {
    private val jdbi = jdbi.installSqlDsl() // once, where the Jdbi is made

    private fun search(s: Search) = selectFrom(t) {
        leftJoinIfUsed(p) { p.id eq t.ownerId } // written only when a condition reads p
        where { t.tenantId eq s.tenant } // required: a null here does not compile
        optional {
            t.status eq s.status // null: no condition
            t.title containsIgnoreCase s.title // null or blank: no condition; % _ \ are escaped
            p.team eq s.team
        }
        orderBy(sorts.parse(s.sort, default = listOf(t.createdAt.desc())))
        seekAfter(s.after?.createdAt, s.after?.id) // keyset: the values of the sort keys of the last row
        limit(20)
    }

    fun page(s: Search): List<Ticket> = jdbi.withHandle<List<Ticket>, Exception> { search(s).list(it) }

    fun total(s: Search): Long = jdbi.withHandle<Long, Exception> { search(s).count(it) } // order and paging dropped

    fun lines(ids: List<Long>): List<TicketLine> = jdbi.withHandle<List<TicketLine>, Exception> { handle ->
        selectInto<TicketLine>(t.id, t.title, p.name).from(t) {
            join(p) { p.id eq t.ownerId }
            where { t.id isIn ids } // an empty list finds nothing; more than 1000 values are split
        }.list(handle)
    }

    fun totals(tenant: Long): List<TeamTotal> = jdbi.withHandle<List<TeamTotal>, Exception> { handle ->
        selectInto<TeamTotal>(p.team, count().into(TeamTotal::tickets), sum(t.price).into(TeamTotal::total)).from(t) {
            join(p) { p.id eq t.ownerId }
            where { t.tenantId eq tenant }
            groupBy(p.team)
            having { count() gte 2L }
            orderBy(sum(t.price).desc())
        }.list(handle)
    }
}
```

What the `where { }` block offers: `eq ne gt gte lt lte` (to a value or to another column), `between`, `isIn`, `notIn`,
`isNull()`, `isNotNull()`, `startsWith contains endsWith` and their `IgnoreCase` forms, `and { }`, `or { }`,
`not { }`, `exists(table) { }`, `notExists(table) { }`, and `raw("...")` with `bind(value)` for what is left.
`optional { }` offers the same with nullable values, plus `whenPresent(value) { }` and `whenTrue(flag) { }`.

## Writing

```kotlin
import money.Money
import org.jdbi.v3.core.Handle
import persistence.sql.delete
import persistence.sql.insert
import persistence.sql.update
import java.time.LocalDateTime

fun open(handle: Handle, tenant: Long, owner: Long, title: String, price: Money): Long =
    insert(t, Ticket(0, owner, Status.OPEN, title, price, LocalDateTime.now(), null)) {
        exclude(t.id) // the database makes the id
        set(t.tenantId, tenant)
    }.executeReturning(handle, t.id)

fun close(handle: Handle, id: Long, price: Money?) {
    update(t) {
        set(t.status, Status.CLOSED)
        set(t.closedAt, LocalDateTime.now())
        setIfPresent(t.price, price)
        where { t.id eq id; t.status eq Status.OPEN } // a second close fails: someone else got there first
    }.executeOne(handle)
}

fun purge(handle: Handle, tenant: Long, before: LocalDateTime): Int = delete(t) {
    where { t.tenantId eq tenant; t.closedAt lt before }
}.execute(handle)
```

`update` and `delete` refuse to run without a required `where { }` condition (call `allRows()` if you mean it), and
refuse conditions on another table (use `exists { }`). `insertAll(table, rows)` sends one batch.

## Hand-written SQL

```kotlin
import org.jdbi.v3.core.Handle
import persistence.sql.SqlFilter

fun titles(handle: Handle, tenant: Long, status: Status?): List<String> {
    val filter = SqlFilter.build { optional { t.status eq status } }
    return filter.bindTo(handle.createQuery("SELECT t.subject FROM tickets t WHERE t.tenant_id = :tenant ${filter.toAndSql()}"))
        .bind("tenant", tenant)
        .mapTo(String::class.java)
        .list()
}
```

## Rules it keeps

- Every value is a bind parameter (`:__qb_0`, ...), bound with its type, so a `null` works on Oracle too. Do not name
  your own parameters `__qb_...`.
- `""` is refused: Oracle stores it as `NULL`. A blank text in `optional { }` means "no condition".
- One query object per JDBI statement; binding a second one to the same statement throws.
- A column of a table that the query does not join, a property the result class lacks or gets twice, a `having` without
  `groupBy`, keyset paging on a nullable column or together with `offset`: all throw before any SQL runs.
- `Money` keeps two decimals, so `12.50` read back from `NUMBER(12,2)` equals the `12.50` written.
