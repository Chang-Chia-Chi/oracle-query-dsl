package dev.oraquery.detekt

import dev.detekt.api.RuleSet
import dev.detekt.api.RuleSetId
import dev.detekt.api.RuleSetProvider

class OracleQueryRules : RuleSetProvider {
    override val ruleSetId = RuleSetId("oracle-query")

    override fun instance() = RuleSet(
        ruleSetId,
        listOf(::ReservedQueryParameter, ::InterpolatedSql, ::ParameterIsNullOr, ::JdbiHandleInLoop),
    )
}
