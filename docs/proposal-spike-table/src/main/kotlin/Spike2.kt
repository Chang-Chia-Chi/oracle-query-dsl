import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.mapper.reflect.ColumnName

enum class Status { OPEN, CLOSED }

// ---- rows: ordinary data classes ----
data class Ticket(
    val id: Long,
    val ownerId: Long,                    // -> owner_id
    val status: Status,                   // enum by name, JDBI default
    @ColumnName("ttl") val title: String, // different column name
    val note: String?,                    // nullable
)
data class Person(val id: Long, val team: String)
data class TicketWithTeam(val id: Long, val title: String, val team: String)

// ---- tables: names and types come from the data class ----
class TicketsTable(alias: String) : Table<Ticket>("tickets", alias, Ticket::class) {
    val id = col(Ticket::id)
    val ownerId = col(Ticket::ownerId)
    val status = col(Ticket::status)
    val title = col(Ticket::title)
    val note = col(Ticket::note)
    val tenantId = column<Long>("tenant_id")  // filter-only
}
class PeopleTable(alias: String) : Table<Person>("people", alias, Person::class) {
    val id = col(Person::id)
    val team = col(Person::team)
}
class BrokenTable(alias: String) : Table<Ticket>("tickets", alias, Ticket::class) {
    val id = col(Ticket::id) // forgot the rest
}

val t = TicketsTable("t")
val p = PeopleTable("p")

fun main() {
    val jdbi = Jdbi.create("jdbc:h2:mem:x;MODE=Oracle;DB_CLOSE_DELAY=-1")
    jdbi.useHandle<Exception> { h ->
        h.execute("CREATE TABLE tickets (id NUMBER(19), owner_id NUMBER(19), tenant_id NUMBER(19), status VARCHAR2(10), ttl VARCHAR2(100), note VARCHAR2(100))")
        h.execute("CREATE TABLE people (id NUMBER(19), team VARCHAR2(10))")
        h.execute("INSERT INTO people VALUES (1,'red'),(2,'blue')")
        h.execute("INSERT INTO tickets VALUES (1,1,7,'OPEN','one',NULL),(2,2,7,'CLOSED','two','n'),(3,1,8,'OPEN','three',NULL)")

        val q1 = select(t).optional { t.tenantId eq 7L; t.status eq Status.OPEN; t.ownerId eq null }
        println("== select(t)\n${q1.toSql()}\n-> ${q1.list(h)}")

        val q2 = selectInto<TicketWithTeam>(t, t.id, t.title, p.team).join(p, "${p.id} = ${t.ownerId}")
        println("== partial + join\n${q2.toSql()}\n-> ${q2.list(h)}")

        for ((label, block) in listOf<Pair<String, () -> Any>>(
            "table forgot columns" to { select(BrokenTable("b")) },
            "projection misses a field" to { selectInto<TicketWithTeam>(t, t.id, t.title) },
            "two ids in projection" to { selectInto<TicketWithTeam>(t, t.id, t.title, p.team, p.id) },
        )) println("== $label: " + runCatching(block).exceptionOrNull()?.message)
    }
}
