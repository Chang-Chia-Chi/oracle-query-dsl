package architecture

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaAccess
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi

private const val QUERY_LAYER = "..persistence.query.."
private const val QUERY_DSL = "..persistence.query.dsl.."
private const val PERSISTENCE = "..persistence.."
private const val SQL_DSL = "..persistence.sql.."
private const val MONEY = "money.."
private val WRITES = setOf("Insert", "Update", "Delete", "WriteKt")
private val TRANSACTION_CALLS = setOf("inTransaction", "useTransaction")

private object OpensTransaction : DescribedPredicate<JavaAccess<*>>("a JDBI transaction is opened") {
    override fun test(access: JavaAccess<*>): Boolean =
        access.target.name in TRANSACTION_CALLS &&
            listOf(Jdbi::class.java, Handle::class.java).any { access.targetOwner.isAssignableTo(it) }
}

private object SqlWrite : DescribedPredicate<JavaClass>("a write of the SQL DSL (insert, update, delete)") {
    override fun test(type: JavaClass): Boolean =
        type.packageName.endsWith("persistence.sql") && type.simpleName in WRITES
}

object ArchitectureRules {
    val dslStaysInQueryLayer: ArchRule = noClasses()
        .that().resideOutsideOfPackage(QUERY_LAYER)
        .should().dependOnClassesThat().resideInAPackage(QUERY_DSL)
        .because("the query DSL is an implementation detail of the read-only query layer")

    /** Covers `Handle` too: `jdbi.withHandle { it.inTransaction { ... } }` is the same thing in two steps. */
    val queryLayerOpensNoTransaction: ArchRule = noClasses()
        .that().resideInAPackage(QUERY_LAYER)
        .should().accessTargetWhere(OpensTransaction)
        .because("the query layer only reads; transactions belong to the tx layer")

    val sqlStaysInPersistence: ArchRule = noClasses()
        .that().resideOutsideOfPackage(PERSISTENCE)
        .should().dependOnClassesThat().resideInAPackage(SQL_DSL)
        .because("SQL is written in the persistence layer; the domain sees repositories, not queries")

    val queryLayerDoesNotWrite: ArchRule = noClasses()
        .that().resideInAPackage(QUERY_LAYER)
        .should().dependOnClassesThat(SqlWrite)
        .because("the query layer only reads; writes belong to the tx layer")

    /** Domain classes hold [money.Money], so it must not bring persistence (or anything else) along. */
    val moneyDependsOnNothing: ArchRule = classes()
        .that().resideInAPackage(MONEY)
        .should().onlyDependOnClassesThat()
        .resideInAnyPackage(MONEY, "java..", "kotlin..", "org.jetbrains.annotations..")
        .because("Money is a domain value type")
}
