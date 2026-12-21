import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.argument.AbstractArgumentFactory
import org.jdbi.v3.core.argument.Argument
import org.jdbi.v3.core.config.ConfigRegistry
import org.jdbi.v3.core.mapper.ColumnMapper
import java.math.BigDecimal
import java.math.RoundingMode
import java.sql.Types

/** An amount with exactly two decimals, so 12.5 and 12.50 are one value. */
@JvmInline
value class Money private constructor(val amount: BigDecimal) : Comparable<Money> {
    override fun compareTo(other: Money) = amount.compareTo(other.amount)

    companion object {
        /** Rejects a third decimal instead of rounding it away. */
        fun of(amount: BigDecimal) = Money(amount.setScale(2, RoundingMode.UNNECESSARY))
        fun of(text: String) = of(BigDecimal(text))
    }
}

data class Payment(val id: Long, val amount: Money, val fee: Money?)

class PaymentsTable(alias: String) : Table<Payment>("payments", alias, Payment::class) {
    val id = col(Payment::id)
    val amount = col(Payment::amount)
    val fee = col(Payment::fee)
}

fun Jdbi.registerMoney(): Jdbi = apply {
    registerColumnMapper(Money::class.java, ColumnMapper { rs, i, _ -> rs.getBigDecimal(i)?.let(Money::of) })
    registerArgument(object : AbstractArgumentFactory<Money>(Types.NUMERIC) {
        override fun build(value: Money, config: ConfigRegistry) = Argument { p, s, _ -> s.setBigDecimal(p, value.amount) }
    })
}

fun main() {
    val jdbi = Jdbi.create(System.getenv("JDBC_URL") ?: "jdbc:h2:mem:m;MODE=Oracle;DB_CLOSE_DELAY=-1",
        System.getenv("JDBC_USER") ?: "sa", System.getenv("JDBC_PASSWORD") ?: "").registerMoney()
    jdbi.useHandle<Exception> { h ->
        runCatching { h.execute("DROP TABLE payments") }
        h.execute("CREATE TABLE payments (id NUMBER(19), amount NUMBER(12,2), fee NUMBER(12,2))")
        h.createUpdate("INSERT INTO payments VALUES (1, :a, NULL)").bind("a", Money.of("12.50")).execute()
        h.execute("INSERT INTO payments VALUES (2, 7, 0.3)")
        val raw = h.createQuery("SELECT amount FROM payments WHERE id = 1").mapTo(BigDecimal::class.java).one()
        println("raw BigDecimal: $raw, equals 12.50? ${raw == BigDecimal("12.50")}, compareTo: ${raw.compareTo(BigDecimal("12.50"))}")
        val pt = PaymentsTable("x")
        val q = select(pt).optional { pt.amount eq Money.of("12.5") }
        val rows = q.list(h)
        println("== Money\n${q.toSql()}\n-> $rows")
        println("equals expected? ${rows == listOf(Payment(1, Money.of("12.50"), null))}")
        println("all: ${select(pt).list(h)}")
        println("third decimal: ${runCatching { Money.of("1.005") }.exceptionOrNull()}")
    }
}
