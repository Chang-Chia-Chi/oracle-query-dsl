package architecture

import architecture.fixture.domain.DomainHoldingDsl
import architecture.fixture.domain.DomainUsingDsl
import architecture.fixture.domain.PlainDomain
import architecture.fixture.persistence.query.PlainQuery
import architecture.fixture.persistence.query.QueryInHandleTransaction
import architecture.fixture.persistence.query.QueryInTransaction
import architecture.fixture.persistence.query.QueryUsingTransaction
import architecture.fixture.persistence.tx.PlainTx
import architecture.fixture.persistence.tx.TxUsingDsl
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.lang.ArchRule
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readLines

private const val MAX_DSL_LINES = 400

class ArchitectureTest {
    private fun ArchRule.checkOn(vararg classes: Class<*>) = check(ClassFileImporter().importClasses(*classes))

    private fun ArchRule.rejects(type: Class<*>) {
        assertThrows(AssertionError::class.java) { checkOn(type) }
    }

    @Test
    fun `production code keeps the rules`() {
        val production = ClassFileImporter().importPath(Path.of("target/classes"))
        ArchitectureRules.dslStaysInQueryLayer.check(production)
        ArchitectureRules.queryLayerOpensNoTransaction.check(production)
    }

    @ParameterizedTest
    @ValueSource(classes = [DomainUsingDsl::class, DomainHoldingDsl::class, TxUsingDsl::class])
    fun `the DSL outside the query layer is rejected`(type: Class<*>) =
        ArchitectureRules.dslStaysInQueryLayer.rejects(type)

    @Test
    fun `the DSL inside the query layer is accepted`() =
        ArchitectureRules.dslStaysInQueryLayer.checkOn(
            PlainDomain::class.java,
            PlainTx::class.java,
            PlainQuery::class.java,
        )

    @ParameterizedTest
    @ValueSource(classes = [QueryInTransaction::class, QueryUsingTransaction::class, QueryInHandleTransaction::class])
    fun `a transaction in the query layer is rejected`(type: Class<*>) =
        ArchitectureRules.queryLayerOpensNoTransaction.rejects(type)

    @Test
    fun `reading in the query layer and writing in the tx layer are accepted`() =
        ArchitectureRules.queryLayerOpensNoTransaction.checkOn(PlainQuery::class.java, PlainTx::class.java)

    /** Counts every line that is neither blank nor a comment. */
    @Test
    fun `the DSL stays small enough to read`() {
        val code = Path.of("src/main/kotlin/persistence/query/dsl").listDirectoryEntries("*.kt")
            .flatMap { it.readLines() }
            .map { it.trim() }
            .count { line -> line.isNotEmpty() && listOf("//", "/*", "*").none { line.startsWith(it) } }
        assertTrue(code in 1 until MAX_DSL_LINES, "The query DSL has $code lines of code: review its design")
    }
}
