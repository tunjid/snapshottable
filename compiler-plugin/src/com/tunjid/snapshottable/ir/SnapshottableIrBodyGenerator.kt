/*
 * Copyright 2010-2021 JetBrains s.r.o. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package com.tunjid.snapshottable.ir

import com.tunjid.snapshottable.Snapshottable
import com.tunjid.snapshottable.compat.CompatContext
import com.tunjid.snapshottable.fir.FUN_NAME_TO_SNAPSHOT_MUTABLE
import com.tunjid.snapshottable.fir.FUN_NAME_TO_SPEC
import com.tunjid.snapshottable.fir.MEMBER_FUN_NAME_UPDATE
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.UNDEFINED_OFFSET
import org.jetbrains.kotlin.ir.builders.declarations.buildField
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetField
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin.GeneratedByPlugin
import org.jetbrains.kotlin.ir.declarations.IrField
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.createExpressionBody
import org.jetbrains.kotlin.ir.expressions.IrBody
import org.jetbrains.kotlin.ir.expressions.impl.IrDelegatingConstructorCallImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrInstanceInitializerCallImpl
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.getClass
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.util.isFinalClass
import org.jetbrains.kotlin.ir.util.nonDispatchParameters
import org.jetbrains.kotlin.ir.util.primaryConstructor
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.name.Name

class SnapshottableIrBodyGenerator(
    private val context: IrPluginContext,
    private val compatContext: CompatContext,
) : IrVisitorVoid() {

    override fun visitElement(
        element: IrElement,
    ) {
        when (element) {
            is IrDeclaration,
            is IrFile,
            is IrModuleFragment,
            -> element.acceptChildrenVoid(this)

            else -> Unit
        }
    }

    override fun visitClass(
        declaration: IrClass,
    ) {
        if (!declaration.origin.isSnapshottableOrigin()) {
            return declaration.acceptChildrenVoid(this)
        }

        val declarations = declaration.declarations

        // Only back the properties that correspond to primary-constructor parameters. Other
        // compiler plugins (notably the Compose compiler with its `$stable` marker) inject
        // synthetic properties that happen to land in `declarations` before our IR pass runs,
        // and those have no setter / no matching constructor parameter.
        val primaryConstructor = declaration.primaryConstructor
        val constructorParameterNames = primaryConstructor
            ?.parameters
            ?.mapTo(mutableSetOf()) { it.name }
            .orEmpty()

        val mutablePropertyBackings = declarations
            .filterIsInstance<IrProperty>()
            .filter { it.name in constructorParameterNames }
            .map { generateBacking(declaration, it, context) }

        declarations.addAll(0, mutablePropertyBackings)

        declaration.acceptChildrenVoid(this)
    }

    override fun visitSimpleFunction(
        declaration: IrSimpleFunction,
    ) {
        if (!declaration.origin.isSnapshottableOrigin() || declaration.body != null) return

        declaration.body = when (declaration.name) {
            MEMBER_FUN_NAME_UPDATE ->
                generateUpdateFunction(declaration)

            FUN_NAME_TO_SPEC,
            FUN_NAME_TO_SNAPSHOT_MUTABLE,
            ->
                generateConversionFunction(declaration)

            else -> declaration.body
        }
    }

    override fun visitConstructor(
        declaration: IrConstructor,
    ) {
        if (!declaration.origin.isSnapshottableOrigin()) return
        if (declaration.body == null) {
            declaration.body = generateDefaultConstructor(declaration)
        }
    }

    private fun generateUpdateFunction(
        function: IrSimpleFunction,
    ): IrBody? {
        val receiver = function.dispatchReceiverParameter ?: return null
        val mutableClass = function.parent as? IrClass ?: return null
        val properties = mutableClass.declarations.filterIsInstance<IrProperty>()

        val irBuilder = MutableStateFunctionBuilder(
            pluginContext = context,
            function = function,
        )
        return irBuilder.apply {
            function.parameters
                .filter {
                    it.kind == IrParameterKind.Regular &&
                        with(compatContext) { it.hasDefaultValueCompat() }
                }
                .forEach { irValueParameter ->
                    irValueParameter.defaultValue = defaultValue(irValueParameter)
                }
            // Apply every write in a single mutable snapshot so observers see one atomic change.
            +irWithMutableSnapshot(
                lambdaOrigin = compatContext.localFunctionForLambdaOrigin,
            ) {
                function.nonDispatchParameters.forEach { parameter ->
                    val property = properties.single {
                        it.name == parameter.name
                    }
                    val setter = requireNotNull(property.setter)

                    +irCall(setter).apply {
                        arguments[0] = irGet(receiver)
                        arguments[MutableClassSetterArgumentIndex] = irGet(parameter)
                    }
                }
            }
            +irReturn(irGet(receiver))
        }
            .doBuild()
    }

    private fun generateConversionFunction(
        function: IrSimpleFunction,
    ): IrBody? {
        val irClass = function.returnType.getClass() ?: return null
        val constructorSymbol = irClass.primaryConstructor?.symbol ?: return null

        val receiver = function.dispatchReceiverParameter ?: return null

        val receiverClass = receiver.type
            .getClass()
            ?: return null

        val propertiesByName = receiverClass
            .declarations
            .filterIsInstance<IrProperty>()
            .associateBy { it.name }

        val irBuilder = MutableStateFunctionBuilder(
            pluginContext = context,
            function = function,
        )
        return irBuilder.apply {
            +irReturn(
                irCall(
                    callee = constructorSymbol,
                    type = function.returnType,
                    constructedClass = irClass,
                ).apply {
                    (function.returnType as IrSimpleType)
                        .arguments
                        .forEachIndexed { i, argument -> typeArguments[i] = argument.typeOrNull }
                    constructorSymbol.owner.parameters.forEachIndexed { index, parameter ->
                        val property = propertiesByName[parameter.name]
                            ?: error("No property named '${parameter.name}' on ${receiverClass.name} matching constructor parameter of ${irClass.name}")
                        val backingField = property.backingField
                        arguments[index] = if (receiverClass.isFinalClass && backingField != null) {
                            irGetField(irGet(receiver), backingField)
                        } else {
                            val getter = requireNotNull(property.getter)
                            irCall(getter).apply {
                                arguments[0] = irGet(receiver)
                            }
                        }
                    }
                },
            )
        }
            .doBuild()
    }

    private fun generateDefaultConstructor(
        declaration: IrConstructor,
    ): IrBody? {
        val returnType = declaration.returnType as? IrSimpleType ?: return null
        val parentClass = declaration.parent as? IrClass ?: return null
        val anySymbol = context.irBuiltIns.anyClass.owner.primaryConstructor?.symbol ?: return null

        val irBuilder = DeclarationIrBuilder(context, declaration.symbol)
        return irBuilder.irBlockBody {
            +IrDelegatingConstructorCallImpl(
                UNDEFINED_OFFSET,
                UNDEFINED_OFFSET,
                context.irBuiltIns.anyType,
                anySymbol,
                typeArgumentsCount = 0,
            )
            +IrInstanceInitializerCallImpl(
                UNDEFINED_OFFSET,
                UNDEFINED_OFFSET,
                parentClass.symbol,
                returnType,
            )
        }
    }

    private fun generateBacking(
        klass: IrClass,
        property: IrProperty,
        context: IrPluginContext,
    ): IrField {
        val getter = requireNotNull(property.getter)
        val setter = requireNotNull(property.setter)
        property.backingField = null

        val backingType = getter.returnType

        val primaryConstructor = klass.primaryConstructor
            ?: error("Class does not have a primary constructor")

        val targetValueParameter: IrValueParameter = primaryConstructor.parameters
            .firstOrNull { it.name == property.name }
            ?: error("Constructor parameter 'myParam' not found")

        val snapshotStateMetadata = context.snapshotStateMetadata(backingType)

        val builder = DeclarationIrBuilder(context, klass.symbol)
        val holderField = context.irFactory.buildField {
            origin = Snapshottable.ORIGIN
            visibility = DescriptorVisibilities.PRIVATE
            name = Name.identifier("${property.name}\$SnapshottableHolder")
            type = snapshotStateMetadata.type
            isFinal = true
        }.apply {
            parent = klass
            initializer = factory.createExpressionBody(
                builder.irCall(
                    callee = snapshotStateMetadata.factoryFunction,
                    type = snapshotStateMetadata.type,
                ).apply {
                    snapshotStateMetadata.type
                        .arguments
                        .forEachIndexed { i, argument -> typeArguments[i] = argument.typeOrNull }
                    arguments[0] = builder.irGet(targetValueParameter)
                },
            )
        }

        getter.origin = Snapshottable.ORIGIN
        getter.body = DeclarationIrBuilder(
            generatorContext = context,
            symbol = getter.symbol,
        ).irBlockBody {
            val dispatch = getter.dispatchReceiverParameter!!
            +irReturn(
                irCall(
                    callee = snapshotStateMetadata.valueProperty.owner.getter!!.symbol,
                    type = getter.returnType,
                ).apply {
                    dispatchReceiver = irGetField(
                        receiver = irGet(dispatch),
                        field = holderField,
                    )
                },
            )
        }

        setter.origin = Snapshottable.ORIGIN
        setter.body = DeclarationIrBuilder(
            generatorContext = context,
            symbol = setter.symbol,
        ).irBlockBody {
            val dispatch = setter.dispatchReceiverParameter!!
            +irCall(snapshotStateMetadata.valueProperty.owner.setter!!).apply {
                dispatchReceiver = irGetField(
                    receiver = irGet(dispatch),
                    field = holderField,
                )
                arguments[MutableClassSetterArgumentIndex] = irGet(setter.nonDispatchParameters[0])
            }
        }

        return holderField
    }
}

private fun IrDeclarationOrigin.isSnapshottableOrigin() =
    this is GeneratedByPlugin && pluginKey is Snapshottable.Keys

private const val MutableClassSetterArgumentIndex = 1
