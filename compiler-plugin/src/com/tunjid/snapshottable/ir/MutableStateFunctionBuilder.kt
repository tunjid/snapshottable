package com.tunjid.snapshottable.ir

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.UNDEFINED_OFFSET
import org.jetbrains.kotlin.ir.builders.IrBlockBodyBuilder
import org.jetbrains.kotlin.ir.builders.Scope
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irExprBody
import org.jetbrains.kotlin.ir.builders.irGetField
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrExpressionBody
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrGetValueImpl
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.isFinalClass
import org.jetbrains.kotlin.name.SpecialNames

class MutableStateFunctionBuilder(
    private val pluginContext: IrPluginContext,
    private val function: IrSimpleFunction,
) : IrBlockBodyBuilder(
    context = pluginContext,
    scope = Scope(function.symbol),
    startOffset = UNDEFINED_OFFSET,
    endOffset = UNDEFINED_OFFSET,
) {

    private val irClass = function.parent as IrClass

    private fun IrSimpleFunction.irThis(): IrExpression {
        val irDispatchReceiverParameter = dispatchReceiverParameter!!
        return IrGetValueImpl(
            startOffset,
            endOffset,
            irDispatchReceiverParameter.type,
            irDispatchReceiverParameter.symbol,
        )
    }

    fun defaultValue(
        parameter: IrValueParameter,
    ): IrExpressionBody {
        val property = irClass.declarations
            .filterIsInstance<IrProperty>()
            .first { irProperty ->
                irProperty.name == parameter.name
            }
        return irExprBody(
            irGetProperty(
                receiver = function.irThis(),
                property = property,
            ),
        )
    }

    internal fun irWithMutableSnapshot(
        lambdaOrigin: IrDeclarationOrigin,
        block: IrBlockBodyBuilder.() -> Unit,
    ): IrExpression {
        val unitType = pluginContext.irBuiltIns.unitType
        val lambda = pluginContext.irFactory.buildFun {
            name = SpecialNames.ANONYMOUS
            visibility = DescriptorVisibilities.LOCAL
            origin = lambdaOrigin
            returnType = unitType
        }.apply {
            parent = function
            body = DeclarationIrBuilder(
                generatorContext = pluginContext,
                symbol = symbol,
            ).irBlockBody {
                block()
                +irReturn(irUnit())
            }
        }
        return irCall(pluginContext.withMutableSnapshotFunction(), unitType).apply {
            typeArguments[0] = unitType
            arguments[0] = irGetObject(pluginContext.snapshotCompanionClass())
            arguments[1] = IrFunctionExpressionImpl(
                startOffset = startOffset,
                endOffset = endOffset,
                type = pluginContext.irBuiltIns.functionN(0).typeWith(unitType),
                function = lambda,
                origin = IrStatementOrigin.LAMBDA,
            )
        }
    }

    private fun irGetProperty(
        receiver: IrExpression,
        property: IrProperty,
    ): IrExpression {
        // In some JVM-specific cases, such as when 'allopen' compiler plugin is applied,
        // data classes and corresponding properties can be non-final.
        // We should use getters for such properties (see KT-41284).
        val backingField = property.backingField
        return if (irClass.isFinalClass && backingField != null) {
            irGetField(receiver, backingField)
        } else {
            irCall(property.getter!!).apply {
                arguments[0] = receiver
            }
        }
    }
}
