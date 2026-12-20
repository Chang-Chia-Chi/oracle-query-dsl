package architecture.fixture.persistence.query

import org.jdbi.v3.core.Jdbi
import persistence.query.dsl.WhereClause

class QueryInTransaction(private val jdbi: Jdbi) {
    fun read(): Int = jdbi.inTransaction<Int, Exception> { 1 }
}

class QueryUsingTransaction(private val jdbi: Jdbi) {
    fun read() = jdbi.useTransaction<Exception> { it.execute("SELECT 1 FROM dual") }
}

class QueryInHandleTransaction(private val jdbi: Jdbi) {
    fun read(): Int = jdbi.withHandle<Int, Exception> { h -> h.inTransaction<Int, Exception> { 1 } }
}

class PlainQuery(private val jdbi: Jdbi) {
    fun read(): List<Int> {
        val where = WhereClause.build {}
        return jdbi.withHandle<List<Int>, Exception> { h ->
            where.bindTo(h.createQuery("SELECT 1 FROM dual ${where.toWhereSql()}")).mapTo(Int::class.java).list()
        }
    }
}
