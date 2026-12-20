package app.persistence.query

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OracleSmokeTest {
    @Test
    fun `a real Oracle answers`() {
        val one =
            OracleDb.jdbi.withHandle<Int, Exception> { handle ->
                handle.createQuery("SELECT 1 FROM dual").mapTo(Int::class.java).one()
            }
        assertEquals(1, one)
    }
}
