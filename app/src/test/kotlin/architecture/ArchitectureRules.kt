package architecture

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaAccess
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi

private const val QUERY_LAYER = "..persistence.query.."
private const val QUERY_DSL = "..persistence.query.dsl.."
private val TRANSACTION_CALLS = setOf("inTransaction", "useTransaction")

private object OpensTransaction : DescribedPredicate<JavaAccess<*>>("a JDBI transaction is opened") {
    override fun test(access: JavaAccess<*>): Boolean =
        access.target.name in TRANSACTION_CALLS &&
            listOf(Jdbi::class.java, Handle::class.java).any { access.targetOwner.isAssignableTo(it) }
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
}
