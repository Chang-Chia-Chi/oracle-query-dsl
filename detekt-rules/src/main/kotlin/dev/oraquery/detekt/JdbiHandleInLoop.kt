package dev.oraquery.detekt

import com.intellij.psi.PsiElement
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.isAncestor
import org.jetbrains.kotlin.psi.psiUtil.parents

private val HANDLE_CALLS = setOf("withHandle", "useHandle")
private val ITERATING_CALLS = setOf(
    "forEach", "forEachIndexed", "onEach", "map", "mapNotNull", "mapIndexed", "mapTo", "flatMap",
    "associate", "associateWith", "associateBy", "filter", "any", "all", "none", "sumOf", "fold", "repeat",
)

/** One connection and one statement per element is the N+1 problem; load all elements with one `inList`. */
class JdbiHandleInLoop(config: Config) : Rule(config, "A JDBI handle must not be opened once per element.") {
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (expression.calleeName() !in HANDLE_CALLS) return
        val enclosing = expression.parents.takeWhile { it !is KtNamedFunction }
        if (enclosing.any { it.repeats(expression) }) {
            report(Finding(Entity.from(expression), "${expression.calleeName()} runs once per element; use one query."))
        }
    }

    private fun PsiElement.repeats(call: KtCallExpression): Boolean = when (this) {
        // What a for loop iterates over is evaluated once.
        is KtForExpression -> loopRange?.isAncestor(call) != true
        is KtLoopExpression -> true
        is KtFunctionLiteral -> getParentOfType<KtCallExpression>(strict = true)?.calleeName() in ITERATING_CALLS
        else -> false
    }
}
