package com.tunjid.snapshottable.compat

import java.util.ServiceLoader
import kotlin.reflect.KClass
import org.jetbrains.kotlin.GeneratedDeclarationKey
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.descriptors.Visibility
import org.jetbrains.kotlin.diagnostics.AbstractSourceElementPositioningStrategy
import org.jetbrains.kotlin.diagnostics.DiagnosticFactory0DelegateProvider
import org.jetbrains.kotlin.diagnostics.KtDiagnosticsContainer
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.fir.declarations.FirDeclarationStatus
import org.jetbrains.kotlin.fir.declarations.FirFunction
import org.jetbrains.kotlin.fir.declarations.FirProperty
import org.jetbrains.kotlin.fir.declarations.FirRegularClass
import org.jetbrains.kotlin.fir.expressions.FirAnnotation
import org.jetbrains.kotlin.fir.extensions.FirExtension
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrar
import org.jetbrains.kotlin.fir.plugin.ClassBuildingContext
import org.jetbrains.kotlin.fir.plugin.PropertyBuildingContext
import org.jetbrains.kotlin.fir.plugin.SimpleFunctionBuildingContext
import org.jetbrains.kotlin.fir.symbols.impl.FirClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.types.ConeKotlinType
import org.jetbrains.kotlin.fir.types.FirResolvedTypeRef
import org.jetbrains.kotlin.fir.types.FirTypeRef
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.name.Name

/**
 * Service-locator-dispatched compatibility surface for Kotlin compiler APIs that change shape
 * across versions.
 *
 * A [Factory] implementation lives in each per-version sibling module (e.g. `compiler-compat:k2310`)
 * and is registered via `META-INF/services`. At runtime, [Companion.create] reads the Kotlin
 * compiler version from `META-INF/compiler.version` on the classpath and picks the factory with the
 * highest `minVersion` that is still `<=` the current compiler version.
 *
 * The surface is intentionally narrow — methods enter this interface only when an actual
 * incompatibility between supported Kotlin versions can be demonstrated.
 */
interface CompatContext {

    // ---- Extension registration ----

    /**
     * Registers a [FirExtensionRegistrar]. The registration API moved in 2.4.x; implementations
     * adapt to whichever surface the hosting compiler exposes.
     *
     * Called from `SnapshottablePluginComponentRegistrar.registerExtensions`.
     */
    @CompatApi(
        since = "2.4.0-Beta2",
        reason = CompatApi.Reason.ABI_CHANGE,
        message = "ProjectExtensionDescriptor was replaced by ExtensionPointDescriptor in registerExtension",
    )
    fun CompilerPluginRegistrar.ExtensionStorage.registerFirExtensionCompat(
        extension: FirExtensionRegistrar,
    )

    /**
     * Registers an [IrGenerationExtension]. Counterpart to [registerFirExtensionCompat].
     *
     * Called from `SnapshottablePluginComponentRegistrar.registerExtensions`.
     */
    @CompatApi(
        since = "2.4.0-Beta2",
        reason = CompatApi.Reason.ABI_CHANGE,
        message = "ProjectExtensionDescriptor was replaced by ExtensionPointDescriptor in registerExtension",
    )
    fun CompilerPluginRegistrar.ExtensionStorage.registerIrExtensionCompat(
        extension: IrGenerationExtension,
    )

    // ---- FIR declaration-generation DSL (churn hotspot) ----

    /**
     * Wraps `org.jetbrains.kotlin.fir.plugin.createMemberFunction`.
     *
     * The native function returns `FirSimpleFunction` in Kotlin 2.3.0 and earlier; it was renamed
     * to `FirNamedFunction` in 2.3.20. The JVM resolves methods by full descriptor (return type
     * included), so a plugin compiled against the new shape will throw `NoSuchMethodError` when
     * loaded into an IDE that bundles a pre-rename Kotlin compiler.
     *
     * The compat surface returns the stable supertype [FirFunction] — both `FirSimpleFunction`
     * and `FirNamedFunction` extend it, so the interface signature does not churn across
     * versions. Each per-version impl is compiled against its target Kotlin and emits the
     * version-appropriate descriptor at the call site. Callers that need the symbol can do
     * `result.symbol as FirNamedFunctionSymbol` (the symbol class kept its name).
     *
     * Called from `fir/Factory.kt` (`createFunSnapshotUpdate`, `createFunConversion`).
     */
    @CompatApi(
        since = "2.3.20",
        reason = CompatApi.Reason.RENAMED,
        message = "FirSimpleFunction was renamed to FirNamedFunction; return widened to FirFunction",
    )
    fun FirExtension.createMemberFunctionCompat(
        owner: FirClassSymbol<*>,
        key: GeneratedDeclarationKey,
        name: Name,
        returnType: ConeKotlinType,
        config: SimpleFunctionBuildingContext.() -> Unit = {},
    ): FirFunction

    /**
     * Wraps `org.jetbrains.kotlin.fir.plugin.createMemberProperty`.
     *
     * Called from `fir/Factory.kt` (`maybeCreatePropertyOnInterfaceOrMutableClass`).
     */
    @CompatApi(
        since = "2.3.0",
        reason = CompatApi.Reason.COMPAT,
        message = "Wrapped defensively — surrounding builder DSL is inline and prone to ABI churn",
    )
    fun FirExtension.createMemberPropertyCompat(
        owner: FirClassSymbol<*>,
        key: GeneratedDeclarationKey,
        name: Name,
        returnType: ConeKotlinType,
        isVal: Boolean = true,
        hasBackingField: Boolean = true,
        config: PropertyBuildingContext.() -> Unit = {},
    ): FirProperty

    /**
     * Wraps `org.jetbrains.kotlin.fir.plugin.createNestedClass`.
     *
     * Called from `fir/Factory.kt` (`generateMutableClass`).
     */
    @CompatApi(
        since = "2.3.0",
        reason = CompatApi.Reason.COMPAT,
        message = "Wrapped defensively — surrounding builder DSL is inline and prone to ABI churn",
    )
    fun FirExtension.createNestedClassCompat(
        owner: FirClassSymbol<*>,
        name: Name,
        key: GeneratedDeclarationKey,
        classKind: ClassKind = ClassKind.CLASS,
        config: ClassBuildingContext.() -> Unit = {},
    ): FirRegularClass

    /**
     * Wraps `FirAnnotationContainer.replaceAnnotations(...)` for [FirRegularClass]. The replace
     * surface itself is stable, but it sits next to inline FIR builder DSL (`buildAnnotation`,
     * `buildResolvedTypeRef`, `FirEmptyAnnotationArgumentMapping`) used to construct the input —
     * pinning the mutation behind a per-version impl gives us a single hook to swap if the
     * surrounding construction shape moves.
     *
     * Called from `fir/Factory.kt` (`applyComposeStableAnnotation`).
     */
    @CompatApi(
        since = "2.3.0",
        reason = CompatApi.Reason.COMPAT,
        message = "Wrapped defensively — adjacent FIR annotation builder DSL is inline and prone to ABI churn",
    )
    fun FirRegularClass.replaceAnnotationsCompat(
        annotations: List<FirAnnotation>,
    )

    // ---- Phase-independent type resolution ----

    /**
     * Resolves [typeRef] to a [FirResolvedTypeRef] using [contextSymbol]'s containing file as
     * the scope owner.
     *
     * Use when a plugin runs in a phase earlier than `TYPES` (e.g. nested-class generation
     * inside `SUPER_TYPES`) and `FirTypeParameterSymbol.resolvedBounds` would crash because the
     * underlying ref is still a `FirUserTypeRef`. This bypasses phase resolution by driving
     * `FirSpecificTypeResolverTransformer` over the file's importing scopes directly.
     *
     * Returns the input unchanged if it is already a [FirResolvedTypeRef].
     *
     * Lives in [CompatContext] because both `FirSpecificTypeResolverTransformer`'s constructor
     * and `TypeResolutionConfiguration`'s parameters churn across Kotlin versions.
     *
     * Called from `fir/Factory.kt` (`generateMutableClass` — propagating spec type-parameter
     * bounds onto the generated `SnapshotMutable` class).
     */
    @CompatApi(
        since = "2.3.0",
        reason = CompatApi.Reason.COMPAT,
        message = "Wraps FirSpecificTypeResolverTransformer + TypeResolutionConfiguration; both ctors churn",
    )
    fun FirExtension.resolveTypeRefCompat(
        typeRef: FirTypeRef,
        contextSymbol: FirRegularClassSymbol,
    ): FirResolvedTypeRef

    // ---- Defensive wrap: FirDeclarationStatus.copy ----

    /**
     * Wraps `FirDeclarationStatus.copy(...)`. The native copy signature has churned (e.g. added
     * `hasMustUseReturnValue`/`returnValueStatus` parameters) across 2.3.x. Snapshottable only
     * needs to flip `isOverride`, so the compat surface exposes just the three fields we care
     * about.
     *
     * Called from `fir/SnapshottableStatusTransformer.transformStatus`.
     */
    @CompatApi(
        since = "2.3.0",
        reason = CompatApi.Reason.ABI_CHANGE,
        message = "Native copy() gained hasMustUseReturnValue/returnValueStatus across 2.3.x",
    )
    fun FirDeclarationStatus.copyCompat(
        isOverride: Boolean = this.isOverride,
        visibility: Visibility? = this.visibility,
        modality: Modality? = this.modality,
    ): FirDeclarationStatus

    // ---- IR declaration origins ----

    /**
     * Wraps `IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA`. Its companion getter returns
     * `IrDeclarationOriginImpl` in Kotlin 2.3.0 and was widened to `IrDeclarationOrigin` in
     * 2.3.20, so a plugin compiled against the new shape throws `NoSuchMethodError` on older
     * compilers.
     *
     * Called from `ir/SnapshottableIrBodyGenerator.kt` (`generateUpdateFunction`, for the lambda
     * passed to `Snapshot.withMutableSnapshot`).
     */
    @CompatApi(
        since = "2.3.20",
        reason = CompatApi.Reason.ABI_CHANGE,
        message = "IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA getter return type widened from IrDeclarationOriginImpl",
    )
    val localFunctionForLambdaOrigin: IrDeclarationOrigin

    // ---- IR parameter queries ----

    /**
     * Wraps `org.jetbrains.kotlin.ir.util.hasDefaultValue`. Kotlin 2.5.0 added an optional
     * lambda parameter to it, so the one-argument JVM method a plugin compiled against 2.4.x
     * calls no longer exists, and the call throws `NoSuchMethodError` on a 2.5.0 compiler.
     *
     * Called from `ir/SnapshottableIrBodyGenerator.kt` (`generateUpdateFunction`, to find the
     * `update` parameters that need a default value).
     */
    @CompatApi(
        since = "2.5.0",
        reason = CompatApi.Reason.ABI_CHANGE,
        message = "IrValueParameter.hasDefaultValue gained an optional lambda parameter",
    )
    fun IrValueParameter.hasDefaultValueCompat(): Boolean

    // ---- Diagnostics ----

    /**
     * Builds the delegate provider behind `error0`/`warning0` diagnostic declarations. Those
     * helpers are inline, so their `DiagnosticFactory0DelegateProvider` constructor call is
     * compiled into the plugin. Kotlin 2.5.20 dropped the `psiType: KClass<*>` parameter from
     * that constructor, so the call throws `NoSuchMethodError` on a 2.5.20 compiler.
     *
     * Called from `fir/checkers/SnapshottableDiagnostics.kt` (`error0Compat`).
     */
    @CompatApi(
        since = "2.5.20",
        reason = CompatApi.Reason.ABI_CHANGE,
        message = "DiagnosticFactory0DelegateProvider's constructor dropped its psiType parameter",
    )
    fun KtDiagnosticsContainer.diagnosticFactory0Compat(
        severity: Severity,
        positioningStrategy: AbstractSourceElementPositioningStrategy,
        psiType: KClass<*>,
    ): DiagnosticFactory0DelegateProvider

    // ---- Factory / ServiceLoader plumbing ----

    companion object Companion {
        private fun loadFactories(): Sequence<Factory> {
            return ServiceLoader.load(Factory::class.java, Factory::class.java.classLoader).asSequence()
        }

        /**
         * Load [factories][Factory] and pick the highest compatible version (by [Factory.minVersion]).
         *
         * `dev` track versions are special-cased to avoid issues with divergent release tracks.
         *
         * When the current version is a dev build:
         * 1. First, look for dev track factories and compare only within the dev track
         * 2. If no dev factory matches, fall back to non-dev factories
         *
         * This ensures that a dev build like 2.3.20-dev-7791 doesn't incorrectly match a 2.3.20-Beta1
         * factory just because beta > dev in maturity ordering.
         */
        internal fun resolveFactory(
            knownVersion: KotlinToolingVersion? = null,
            factories: Sequence<Factory> = loadFactories(),
        ): Factory {
            // TODO short-circuit if we hit a factory with the exact version
            val factoryDataList =
                factories
                    .mapNotNull { factory ->
                        // Filter out any factories that can't compute the Kotlin version, as
                        // they're _definitely_ not compatible
                        try {
                            FactoryData(factory.currentVersion, factory)
                        } catch (_: Throwable) {
                            null
                        }
                    }
                    .toList()

            val currentVersion =
                knownVersion ?: factoryDataList.firstOrNull()?.version ?: error("No factories available")

            val targetFactory = resolveFactoryForVersion(currentVersion, factoryDataList)
            return targetFactory
                ?: error(
                    """
            Unrecognized Kotlin version!

            Available factories for: ${factories.joinToString(separator = "\n") { it.minVersion }}
            Detected version(s): ${factories.map { it.currentVersion }.distinct().joinToString(separator = "\n")}
          """
                        .trimIndent(),
                )
        }

        private fun resolveFactoryForVersion(
            currentVersion: KotlinToolingVersion,
            factoryDataList: List<FactoryData>,
        ): Factory? {
            // If current version is DEV, try DEV track factories first
            if (currentVersion.isDev) {
                val devFactories = factoryDataList.filter {
                    KotlinToolingVersion(it.factory.minVersion).isDev
                }
                val devMatch = findHighestCompatibleFactory(currentVersion, devFactories)
                if (devMatch != null) {
                    return devMatch
                }

                // Fall back to non-DEV factories.
                // Use the base version (strip dev classifier) for comparison, because
                // 2.2.20-dev-5812 is a dev build OF 2.2.20 and should match the 2.2.20 factory,
                // but KotlinToolingVersion ordering puts DEV < STABLE so the comparison would
                // otherwise exclude it.
                val nonDevFactories = factoryDataList.filter {
                    !KotlinToolingVersion(it.factory.minVersion).isDev
                }
                val baseVersion =
                    KotlinToolingVersion(
                        currentVersion.major,
                        currentVersion.minor,
                        currentVersion.patch,
                        null,
                    )
                return findHighestCompatibleFactory(baseVersion, nonDevFactories)
            }

            // For non-DEV versions, only consider non-DEV factories
            val nonDevFactories = factoryDataList.filter {
                !KotlinToolingVersion(it.factory.minVersion).isDev
            }
            return findHighestCompatibleFactory(currentVersion, nonDevFactories)
        }

        private fun findHighestCompatibleFactory(
            currentVersion: KotlinToolingVersion,
            factoryDataList: List<FactoryData>,
        ): Factory? {
            return factoryDataList
                .filter { (_, factory) -> currentVersion >= KotlinToolingVersion(factory.minVersion) }
                .maxByOrNull { (_, factory) -> KotlinToolingVersion(factory.minVersion) }
                ?.factory
        }

        fun create(knownVersion: KotlinToolingVersion? = null): CompatContext =
            resolveFactory(knownVersion).create()

        /**
         * Loads the raw `META-INF/compiler.version` from the classpath, runs it through the
         * built-in [CompilerVersionAliases] table (overlaid by [userAliases]), and resolves the
         * matching factory. Returns `null` if no version can be detected, or if the alias table
         * marks the detected version as [CompilerVersionAliases.CLI_ONLY] — in either case the
         * caller should skip plugin registration rather than crash.
         *
         * This is the path IDE-hosted plugins should use: IntelliJ and Android Studio routinely
         * report fake compiler version strings (e.g. `2.3.20-ij253-87`, `2.3.255-dev-255`) that
         * don't correspond to any real Kotlin release. The alias table maps those to the actual
         * underlying compiler version so factory selection picks the right impl.
         */
        fun createForRuntime(
            userAliases: Map<String, String> = emptyMap(),
        ): CompatContext? {
            val rawVersion = Factory.loadCompilerVersionOrNull() ?: return null
            val resolved = CompilerVersionAliases.map(rawVersion, userAliases) ?: return null
            return create(resolved)
        }
    }

    interface Factory {
        val minVersion: String

        /** Attempts to get the current compiler version or throws and exception if it cannot. */
        val currentVersion: String
            get() = loadCompilerVersionString()

        fun create(): CompatContext

        companion object Companion {
            private const val COMPILER_VERSION_FILE = "META-INF/compiler.version"

            fun loadCompilerVersion(): KotlinToolingVersion {
                return KotlinToolingVersion(loadCompilerVersionString())
            }

            fun loadCompilerVersionOrNull(): KotlinToolingVersion? {
                return loadCompilerVersionStringOrNull()?.let(::KotlinToolingVersion)
            }

            fun loadCompilerVersionString(): String {
                return loadCompilerVersionStringOrNull()
                    ?: throw AssertionError(
                        "'$COMPILER_VERSION_FILE' not found in the classpath or was blank",
                    )
            }

            fun loadCompilerVersionStringOrNull(): String? {
                val inputStream =
                    FirExtensionRegistrar::class.java.classLoader?.getResourceAsStream(COMPILER_VERSION_FILE)
                        ?: return null
                return inputStream.bufferedReader().use { it.readText() }.takeUnless { it.isBlank() }
            }
        }
    }

    private data class FactoryData(
        val version: KotlinToolingVersion,
        val factory: Factory,
    ) {
        companion object {
            operator fun invoke(version: String, factory: Factory): FactoryData =
                FactoryData(KotlinToolingVersion(version), factory)
        }
    }
}
