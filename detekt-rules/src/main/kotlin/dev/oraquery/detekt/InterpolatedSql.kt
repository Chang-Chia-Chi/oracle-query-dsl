package dev.oraquery.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

private val STATEMENT_FACTORIES =
    setOf("createQuery", "createUpdate", "createCall", "createScript", "prepareBatch", "execute", "select")
private val DSL_OUTPUT = setOf("toSql", "toCountSql", "toWhereSql", "toAndSql")
private val LAYOUT_ONLY = setOf("trimIndent", "trimMargin")
private val LOADS_A_FILE = setOf("readText")
private val RAW_PREDICATES = setOf("ifNotNull", "ifTrue")
private val ASSIGNMENTS = setOf(KtTokens.EQ, KtTokens.PLUSEQ)

/**
 * SQL handed to JDBI is literal text plus the output of the query DSL, nothing else. In the raw predicates of the DSL,
 * the value that `ifNotNull` hands to its lambda must go through `bind`.
 *
 * Works on syntax, so it follows a name only to a property of the same file. SQL that arrives as a function parameter
 * or from another file is not judged; the result of an unknown function is refused.
 */
class InterpolatedSql(config: Config) : Rule(config, "Only query DSL output may be put into SQL text.") {
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (expression.calleeName() in RAW_PREDICATES) checkRawPredicate(expression)
        if (expression.calleeName() !in STATEMENT_FACTORIES) return
        val sql = expression.valueArguments.firstOrNull()?.getArgumentExpression() ?: return
        val intruder = sql.intruder(isPart = false, seen = mutableSetOf()) ?: return
        report(
            Finding(
                Entity.from(sql),
                "'${intruder.text.lines().first()}' is built into SQL text: bind it, or use the query DSL.",
            ),
        )
    }

    private fun checkRawPredicate(call: KtCallExpression) {
        val lambda = call.valueArguments.lastOrNull()?.getArgumentExpression() as? KtLambdaExpression ?: return
        val values = lambda.valueParameters
            .flatMap { it.destructuringDeclaration?.entries?.map { entry -> entry.name } ?: listOf(it.name) }
            .ifEmpty { listOf("it") }
        lambda.collectDescendantsOfType<KtStringTemplateExpression>().flatMap { it.entries.toList() }
            .mapNotNull { it.expression }
            .filter { it.receiverRoot().text in values }
            .forEach { report(Finding(Entity.from(it), "'${it.text}' is built into SQL text: use bind(${it.text}).")) }
    }

    /** `a` of `a.b.c()`. */
    private fun KtExpression.receiverRoot(): KtExpression =
        if (this is KtQualifiedExpression) receiverExpression.receiverRoot() else this

    /**
     * The first piece of this SQL that is neither literal nor DSL output.
     * [isPart] is true once the expression is an operand of `+`; a whole argument such as `SQL` is fine by itself.
     */
    private fun KtExpression.intruder(isPart: Boolean, seen: MutableSet<KtProperty>): KtExpression? = when (this) {
        is KtParenthesizedExpression -> expression?.intruder(isPart, seen)
        is KtStringTemplateExpression ->
            entries.mapNotNull { it.expression }.firstOrNull { !it.isDslOutput() }
        is KtBinaryExpression ->
            if (isConcatenation || operationToken == KtTokens.ELVIS) {
                left?.intruder(isPart = true, seen) ?: right?.intruder(isPart = true, seen)
            } else {
                this
            }
        is KtIfExpression -> then?.intruder(isPart, seen) ?: `else`?.intruder(isPart, seen)
        is KtWhenExpression -> entries.firstNotNullOfOrNull { it.expression?.intruder(isPart, seen) }
        is KtNameReferenceExpression -> {
            val property = property()
            if (property == null) takeIf { isPart } else property.intruder(seen)
        }
        else -> when (calleeName()) {
            in DSL_OUTPUT -> null
            in LOADS_A_FILE, null -> takeIf { isPart }
            in LAYOUT_ONLY -> (this as? KtQualifiedExpression)?.receiverExpression?.intruder(isPart, seen)
            else -> this
        }
    }

    /** Checks the initial value of a property and everything later assigned or appended to it. */
    private fun KtProperty.intruder(seen: MutableSet<KtProperty>): KtExpression? {
        if (!seen.add(this)) return null
        val assigned = parent.collectDescendantsOfType<KtBinaryExpression> {
            it.operationToken in ASSIGNMENTS && it.left?.text == name
        }
        return initializer?.intruder(isPart = false, seen) ?: assigned.firstNotNullOfOrNull {
            it.right?.intruder(isPart = it.operationToken == KtTokens.PLUSEQ, seen)
        }
    }

    private fun KtExpression.isDslOutput(): Boolean {
        val value = withoutParentheses()
        val source = if (value is KtNameReferenceExpression) value.property()?.initializer else value
        return source?.calleeName() in DSL_OUTPUT
    }
}
