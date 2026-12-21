package money

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * An amount with exactly two decimals. Oracle's `NUMBER(12,2)` keeps no scale, so `12.50` comes back as `12.5`, and
 * [BigDecimal.equals] tells those apart; two [Money] of the same amount are equal.
 *
 * A domain type: it depends on nothing but the JDK, so domain classes may hold it. `persistence.sql.installSqlDsl()`
 * teaches JDBI to read and bind it.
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
