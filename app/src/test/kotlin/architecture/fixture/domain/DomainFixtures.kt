package architecture.fixture.domain

import persistence.query.dsl.WhereClause

class DomainUsingDsl {
    fun filter() = WhereClause.build {}.toWhereSql()
}

class DomainHoldingDsl(val filter: WhereClause?)

class PlainDomain(val name: String)

class DomainUsingSql {
    fun filter() = persistence.sql.SqlFilter.build {}.toWhereSql()
}
