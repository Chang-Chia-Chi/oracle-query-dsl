package dev.oraquery.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtEscapeStringTemplateEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/** Looks for [pattern] in string literals. Literals joined with `+` are read as one text. */
abstract class SqlTextRule(
    config: Config,
    private val problem: String,
    private val pattern: Regex,
) : Rule(config, problem) {
    override fun visitStringTemplateExpression(expression: KtStringTemplateExpression) {
        super.visitStringTemplateExpression(expression)
        val whole = expression.wholeConcatenation()
        val isFirst = whole.collectDescendantsOfType<KtStringTemplateExpression>().firstOrNull() == expression
        if (isFirst && pattern.containsMatchIn(whole.sqlText())) {
            report(Finding(Entity.from(expression), problem))
        }
    }

    private fun KtExpression.wholeConcatenation(): KtExpression {
        val outer = parent
        val continues = outer is KtParenthesizedExpression || (outer is KtBinaryExpression && outer.isConcatenation)
        return if (continues) (outer as KtExpression).wholeConcatenation() else this
    }

    private fun KtExpression.sqlText(): String = when (this) {
        is KtParenthesizedExpression -> expression?.sqlText().orEmpty()
        is KtBinaryExpression -> left?.sqlText().orEmpty() + right?.sqlText().orEmpty()
        is KtStringTemplateExpression -> entries.joinToString("") { entry ->
            when (entry) {
                is KtEscapeStringTemplateEntry -> entry.unescapedValue
                else -> entry.expression?.sqlText() ?: entry.text
            }
        }
        else -> if (isPlaceholder()) ":bound" else " $text "
    }

    /** `bind(x)`, or a name the file declares as `val p = bind(x)`. */
    private fun KtExpression.isPlaceholder(): Boolean =
        calleeName() == "bind" ||
            (this is KtNameReferenceExpression && property()?.initializer?.calleeName() == "bind")
}

/** The query DSL owns these names; a hand-written one would silently take over, or lose, one of its values. */
class ReservedQueryParameter(config: Config) : SqlTextRule(
    config,
    "Parameter names starting with __qb_ belong to the query DSL; pick another name.",
    Regex("""[:<]__qb_|^__qb_\d"""),
)

/** Oracle peeks at one bind value and then keeps one plan for both meanings, usually a full table scan. */
class ParameterIsNullOr(config: Config) : SqlTextRule(
    config,
    "':param IS NULL OR ...' costs the index; leave the predicate out instead, as the query DSL does for null.",
    Regex("""(:\w+\s*\)?\s+IS\s+NULL[\s)]+OR\b)|(\bOR[\s(]+:\w+\s*\)?\s+IS\s+NULL\b)""", RegexOption.IGNORE_CASE),
)
