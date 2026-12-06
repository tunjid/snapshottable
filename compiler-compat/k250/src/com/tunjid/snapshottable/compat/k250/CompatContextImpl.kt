package com.tunjid.snapshottable.compat.k250

import com.tunjid.snapshottable.compat.CompatContext
import com.tunjid.snapshottable.compat.k250_dev_7307.CompatContextImpl as DelegateType
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.descriptors.Visibility
import org.jetbrains.kotlin.fir.copy as copyDeclarationNative
import org.jetbrains.kotlin.fir.declarations.FirDeclarationStatus
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.util.hasDefaultValue

public open class CompatContextImpl : CompatContext by DelegateType() {

    // FirDeclarationStatus.copy gained an isRichError parameter in the 2.5.0 cycle, which changes
    // the copy$default descriptor. Recompiling here links against the new shape.
    override fun FirDeclarationStatus.copyCompat(
        isOverride: Boolean,
        visibility: Visibility?,
        modality: Modality?,
    ): FirDeclarationStatus = copyDeclarationNative(
        isOverride = isOverride,
        visibility = visibility,
        modality = modality,
    )

    // hasDefaultValue gained an optional lambda parameter in 2.5.0. Recompiling here calls the
    // new two-argument method through its $default bridge.
    override fun IrValueParameter.hasDefaultValueCompat(): Boolean = hasDefaultValue()

    public class Factory : CompatContext.Factory {
        override val minVersion: String = "2.5.0"
        override fun create(): CompatContext = CompatContextImpl()
    }
}
