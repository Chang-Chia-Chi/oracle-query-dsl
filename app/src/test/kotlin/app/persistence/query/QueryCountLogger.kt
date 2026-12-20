package app.persistence.query

import org.jdbi.v3.core.statement.SqlLogger
import org.jdbi.v3.core.statement.StatementContext

/** Records every statement JDBI sends, so that a test can assert how many a call needs. */
class QueryCountLogger : SqlLogger {
    val statements = mutableListOf<String>()

    override fun logBeforeExecution(context: StatementContext) {
        statements += context.renderedSql
    }
}
