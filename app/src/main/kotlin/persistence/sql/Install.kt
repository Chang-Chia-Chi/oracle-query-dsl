package persistence.sql

import money.Money
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.argument.AbstractArgumentFactory
import org.jdbi.v3.core.argument.Argument
import org.jdbi.v3.core.config.ConfigRegistry
import org.jdbi.v3.core.mapper.ColumnMapper
import java.sql.Types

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
