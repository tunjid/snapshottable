package com.tunjid.snapshottable.fir.checkers

import com.intellij.psi.PsiElement
import com.tunjid.snapshottable.compat.CompatContext
import org.jetbrains.kotlin.diagnostics.AbstractSourceElementPositioningStrategy
import org.jetbrains.kotlin.diagnostics.DiagnosticFactory0DelegateProvider
import org.jetbrains.kotlin.diagnostics.KtDiagnosticsContainer
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.diagnostics.SourceElementPositioningStrategies

// SnapshottableDiagnostics is a top-level object, so it can't receive the CompatContext the
// registrar builds. It resolves its own the same way. Diagnostics only load once the plugin has
// registered, which means createForRuntime already returned non-null in the registrar.
private val diagnosticFactoryCompatContext by lazy {
    checkNotNull(CompatContext.createForRuntime()) {
        "[snapshottable] No CompatContext for the detected Kotlin compiler version"
    }
}

/**
 * Drop-in replacement for `org.jetbrains.kotlin.diagnostics.error0`. That helper is inline, so
 * it would compile a `DiagnosticFactory0DelegateProvider` constructor call into the plugin, and
 * that constructor's signature differs across compiler versions.
 */
internal inline fun <reified P : PsiElement> KtDiagnosticsContainer.error0Compat(
    positioningStrategy: AbstractSourceElementPositioningStrategy = SourceElementPositioningStrategies.DEFAULT,
): DiagnosticFactory0DelegateProvider = with(diagnosticFactoryCompatContext) {
    diagnosticFactory0Compat(Severity.ERROR, positioningStrategy, P::class)
}
