package money.fixture

/** A value type that drags JDBI into the domain: what the Money rule exists to stop. */
class AmountWithJdbi(val jdbi: org.jdbi.v3.core.Jdbi)
