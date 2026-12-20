package app.persistence.query

import org.jdbi.v3.core.Jdbi
import org.testcontainers.oracle.OracleContainer

/**
 * One real Oracle per test run. `ORACLE_JDBC_URL` / `ORACLE_USER` / `ORACLE_PASSWORD` point at a
 * database that is already running; without them Testcontainers starts one.
 */
object OracleDb {
    val jdbi: Jdbi by lazy {
        val url = System.getenv("ORACLE_JDBC_URL")
        if (url != null) {
            Jdbi.create(url, System.getenv("ORACLE_USER"), System.getenv("ORACLE_PASSWORD"))
        } else {
            val container = OracleContainer("gvenzl/oracle-free:23-slim-faststart").also { it.start() }
            Jdbi.create(container.jdbcUrl, container.username, container.password)
        }
    }
}
