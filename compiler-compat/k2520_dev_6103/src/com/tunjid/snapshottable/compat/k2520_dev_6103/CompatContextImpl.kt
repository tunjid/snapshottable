package com.tunjid.snapshottable.compat.k2520_dev_6103

import com.tunjid.snapshottable.compat.CompatContext
import com.tunjid.snapshottable.compat.k250.CompatContextImpl as DelegateType
import org.jetbrains.kotlin.fir.extensions.FirExtension
import org.jetbrains.kotlin.fir.resolve.ScopeSession
import org.jetbrains.kotlin.fir.resolve.SupertypeSupplier
import org.jetbrains.kotlin.fir.resolve.TypeResolutionConfiguration
import org.jetbrains.kotlin.fir.resolve.providers.firProvider
import org.jetbrains.kotlin.fir.resolve.transformers.FirSpecificTypeResolverTransformer
import org.jetbrains.kotlin.fir.scopes.createImportingScopes
import org.jetbrains.kotlin.fir.symbols.SymbolInternals
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.types.FirResolvedTypeRef
import org.jetbrains.kotlin.fir.types.FirTypeRef

public open class CompatContextImpl : CompatContext by DelegateType() {

    // TypeResolutionConfiguration's constructor changed in the 2.5.20 dev cycle. Recompiling the
    // resolver here links against the new constructor descriptor.
    @OptIn(SymbolInternals::class)
    override fun FirExtension.resolveTypeRefCompat(
        typeRef: FirTypeRef,
        contextSymbol: FirRegularClassSymbol,
    ): FirResolvedTypeRef {
        if (typeRef is FirResolvedTypeRef) return typeRef

        val file = session.firProvider.getFirClassifierContainerFile(contextSymbol)
        val scopes = createImportingScopes(file, session, ScopeSession(), useCaching = true)
        val configuration = TypeResolutionConfiguration(
            scopes = scopes,
            containingClassDeclarations = listOf(contextSymbol.fir),
            useSiteFile = file,
            topContainer = contextSymbol.fir,
        )
        val transformer = FirSpecificTypeResolverTransformer(
            session = session,
            errorTypeAsResolved = false,
            resolveDeprecations = false,
            supertypeSupplier = SupertypeSupplier.Default,
            expandTypeAliases = true,
        )
        return transformer.transformTypeRef(typeRef, configuration)
    }

    public class Factory : CompatContext.Factory {
        override val minVersion: String = "2.5.20-dev-6103"
        override fun create(): CompatContext = CompatContextImpl()
    }
}
