package dev.oraquery.detekt

import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.psiUtil.isAncestor
import org.jetbrains.kotlin.psi.psiUtil.parents

internal val KtBinaryExpression.isConcatenation get() = operationToken == KtTokens.PLUS

/** `f` of `f(x)`, `a.f(x)` and `a?.f(x)`. */
internal fun KtExpression.calleeName(): String? = when (this) {
    is KtCallExpression -> calleeExpression?.text
    is KtQualifiedExpression -> selectorExpression?.calleeName()
    else -> null
}

internal fun KtExpression.withoutParentheses(): KtExpression? =
    if (this is KtParenthesizedExpression) expression?.withoutParentheses() else this

/** The property this name stands for, if the file declares it. Syntax only: a parameter or an import gives `null`. */
internal fun KtNameReferenceExpression.property(): KtProperty? {
    val name = getReferencedName()
    for (scope in parents) {
        val properties = when (scope) {
            is KtClassBody -> scope.properties + scope.allCompanionObjects.flatMap { it.body?.properties.orEmpty() }
            else -> scope.children.filterIsInstance<KtProperty>()
        }
        properties.firstOrNull { it.name == name && !it.isAncestor(this) }?.let { return it }
        if (scope is KtDeclarationWithBody && scope.valueParameters.any { it.name == name }) return null
    }
    return null
}
