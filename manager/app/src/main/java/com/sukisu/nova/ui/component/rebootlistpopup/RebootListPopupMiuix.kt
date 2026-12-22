package com.sukisu.nova.ui.component.rebootlistpopup

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.sukisu.nova.R
import com.sukisu.nova.ui.component.KsuIsValid
import com.sukisu.nova.ui.component.ListPopupDefaults
import com.sukisu.nova.ui.component.miuix.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import com.sukisu.nova.ui.component.miuix.GlassMenuButton
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close2
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

@Composable
fun RebootListPopupMiuix(
    modifier: Modifier = Modifier,
) {
    KsuIsValid {
        val onReboot = rememberRebootAction()
        GlassMenuButton(
            icon = MiuixIcons.Symbol.Close2.toImageVector(),
            contentDescription = stringResource(R.string.reboot),
            modifier = modifier,
            tint = colorScheme.onBackground,
        ) { dismiss ->
            getRebootListOption().forEach { option ->
                GlassPopupItem(
                    text = stringResource(option.labelRes),
                    onClick = {
                        dismiss()
                        onReboot(option.reason)
                    },
                )
            }
        }
    }
}
