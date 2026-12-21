package persistence.sql

import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.argument.AbstractArgumentFactory
import org.jdbi.v3.core.argument.Argument
import org.jdbi.v3.core.config.ConfigRegistry
import org.jdbi.v3.core.mapper.ColumnMapper
import java.math.BigDecimal
import java.math.RoundingMode
import java.sql.Types

/**
 * An amount with exactly two decimals. Oracle's `NUMBER(12,2)` keeps no scale, so `12.50` comes back as `12.5`, and
 * [BigDecimal.equals] tells those apart; two [Money] of the same amount are equal.
 * Do not override `toString` here: Kotlin 2.4.20 fails to compile such a value class inside a string template.
 */
@JvmInline
value class Money private constructor(val amount: BigDecimal) : Comparable<Money> {
    override fun compareTo(other: Money) = amount.compareTo(other.amount)

    /** The sum. */
    operator fun plus(other: Money) = Money(amount + other.amount)

    /** The difference. */
    operator fun minus(other: Money) = Money(amount - other.amount)

    companion object {
        private const val SCALE = 2

        /** Refuses a third decimal instead of rounding it away. */
        fun of(amount: BigDecimal) = Money(amount.setScale(SCALE, RoundingMode.UNNECESSARY))

        /** [of] from text such as `"12.50"`. */
        fun of(amount: String) = of(BigDecimal(amount))
    }
}

/**
 * Teaches [this] JDBI the types the query DSL relies on; call it once where the [Jdbi] is made.
 * Today that is [Money], read and bound as `NUMBER`.
 */
fun Jdbi.installSqlDsl(): Jdbi = apply {
    registerColumnMapper(Money::class.java, ColumnMapper { rs, column, _ -> rs.getBigDecimal(column)?.let(Money::of) })
    registerArgument(object : AbstractArgumentFactory<Money>(Types.NUMERIC) {
        override fun build(value: Money, config: ConfigRegistry) =
            Argument { position, statement, _ -> statement.setBigDecimal(position, value.amount) }
    })
}
