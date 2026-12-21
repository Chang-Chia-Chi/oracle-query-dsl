package architecture.fixture.persistence.tx

import org.jdbi.v3.core.Jdbi
import persistence.query.dsl.WhereClause

class TxUsingDsl {
    fun filter() = WhereClause.build {}.toAndSql()
}

class PlainTx(private val jdbi: Jdbi) {
    fun write() = jdbi.useTransaction<Exception> { it.execute("DELETE FROM t") }
}

class TxWritingSql {
    fun purge(handle: org.jdbi.v3.core.Handle) =
        persistence.sql.delete(persistence.sql.o) { allRows() }.execute(handle)
}
