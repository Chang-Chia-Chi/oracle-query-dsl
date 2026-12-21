import com.querydsl.core.types.PathMetadataFactory
import com.querydsl.sql.OracleTemplates
import com.querydsl.sql.RelationalPathBase
import com.querydsl.sql.SQLQuery
import org.jdbi.v3.core.Jdbi
import org.mybatis.dynamic.sql.AliasableSqlTable
import org.mybatis.dynamic.sql.util.kotlin.elements.column
import org.mybatis.dynamic.sql.util.kotlin.spring.select
import java.sql.JDBCType

// ---------- MyBatis Dynamic SQL ----------
class Tickets : AliasableSqlTable<Tickets>("tickets", ::Tickets) {
    val id = column<Long>(name = "id", jdbcType = JDBCType.BIGINT)
    val ownerId = column<Long>(name = "owner_id", jdbcType = JDBCType.BIGINT)
    val status = column<String>(name = "status", jdbcType = JDBCType.VARCHAR)
    val title = column<String>(name = "title", jdbcType = JDBCType.VARCHAR)
}
class People : AliasableSqlTable<People>("people", ::People) {
    val id = column<Long>(name = "id", jdbcType = JDBCType.BIGINT)
    val team = column<String>(name = "team", jdbcType = JDBCType.VARCHAR)
}
val t = Tickets()
val p = People()

fun mybatis(title: String?, team: String?, owners: List<Long>?, beforeId: Long?) =
    select(t.id, t.title) {
        from(t, "t")
        if (!team.isNullOrBlank()) join(p, "p") { on(p.id) equalTo t.ownerId }
        where {
            t.status isEqualTo "OPEN"
            and { t.title isLikeWhenPresent title?.let { "%$it%" } }
            and { p.team isEqualToWhenPresent team?.ifBlank { null } }
            and { t.ownerId isInWhenPresent owners }
            and { t.id isLessThanWhenPresent beforeId }
        }
        orderBy(t.id.descending())
        fetchFirst(21)
    }

// ---------- Querydsl SQL (hand-written table, no code generation) ----------
class QTickets(alias: String) : RelationalPathBase<QTickets>(QTickets::class.java, PathMetadataFactory.forVariable(alias), null, "TICKETS") {
    val id = createNumber("id", Long::class.javaObjectType)
    val ownerId = createNumber("ownerId", Long::class.javaObjectType)
    val status = createString("status")
    val title = createString("title")
    init {
        addMetadata(id, com.querydsl.sql.ColumnMetadata.named("ID"))
        addMetadata(ownerId, com.querydsl.sql.ColumnMetadata.named("OWNER_ID"))
        addMetadata(status, com.querydsl.sql.ColumnMetadata.named("STATUS"))
        addMetadata(title, com.querydsl.sql.ColumnMetadata.named("TITLE"))
    }
}
val qt = QTickets("t")

fun querydsl(title: String?, owners: List<Long>?, beforeId: Long?) =
    SQLQuery<Any>(OracleTemplates.builder().build())
        .select(qt.id, qt.title).from(qt)
        .where(
            qt.status.eq("OPEN"),
            title?.let { qt.title.containsIgnoreCase(it) },   // null predicates are ignored
            title?.let { qt.status.startsWithIgnoreCase("op") },
            owners?.let { qt.ownerId.`in`(it) },
            beforeId?.let { qt.id.lt(it) },
        )
        .orderBy(qt.id.desc())
        .limit(21)
        .getSQL()

fun main() {
    val jdbi = Jdbi.create(System.getenv("JDBC_URL") ?: "jdbc:h2:mem:x;MODE=Oracle;DB_CLOSE_DELAY=-1", System.getenv("JDBC_USER") ?: "sa", System.getenv("JDBC_PASSWORD") ?: "")
    jdbi.useHandle<Exception> { h ->
        for (old in listOf("tickets", "people", "invoices")) runCatching { h.execute("DROP TABLE $old") }
        h.execute("CREATE TABLE tickets (id NUMBER(19) PRIMARY KEY, owner_id NUMBER(19), status VARCHAR2(10), title VARCHAR2(100))")
        h.execute("CREATE TABLE people (id NUMBER(19) PRIMARY KEY, team VARCHAR2(10))")
        h.execute("INSERT INTO people VALUES (1, 'red'), (2, 'blue')")
        h.execute("INSERT INTO tickets VALUES (1,1,'OPEN','abc one'),(2,2,'OPEN','abc two'),(3,1,'CLOSED','abc three'),(4,1,'OPEN','abc'),(10,1,'OPEN','abc ten')")
        for (args in listOf(listOf<Any?>("abc", "red", listOf(1L, 2L), 9L), listOf<Any?>(null, null, null, null))) {
            @Suppress("UNCHECKED_CAST")
            val s = mybatis(args[0] as String?, args[1] as String?, args[2] as List<Long>?, args[3] as Long?)
            println("== MyBatis $args\n${s.selectStatement}\nparams=${s.parameters}")
            println("rows=" + h.createQuery(s.selectStatement).bindMap(s.parameters).mapToMap().list())
        }
        for (v in listOf("50%", "a_c")) {
            val m = mybatis(v, null, null, null)
            println("MyBatis title=$v -> ${m.parameters}  rows=" + h.createQuery(m.selectStatement).bindMap(m.parameters).mapToMap().list())
        }
        val q = querydsl("ABC", listOf(1L, 2L), 9L)
        println("== Querydsl\n${q.sql}\nbindings=${q.nullFriendlyBindings}")
        val query = h.createQuery(q.sql)
        q.nullFriendlyBindings.forEachIndexed { i, v -> query.bind(i, v) }
        println("rows=" + query.mapToMap().list())
    }
}
