package com.esp32remote.app.ui.device

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.esp32remote.app.data.RmParam

/** How a parameter is shown and edited. */
sealed interface ParamControl {
    /** Not shown at all. */
    data object Hidden : ParamControl
    data object Toggle : ParamControl
    data class Slider(val min: Float, val max: Float, val step: Float) : ParamControl
    data class Dropdown(val options: List<Any?>) : ParamControl
    data object TextInput : ParamControl
    data object ReadOnly : ParamControl
}

/** Names of the standard parameter and service types of ESP RainMaker. */
object RmTypes {
    const val NAME = "esp.param.name"
    const val POWER = "esp.param.power"
    const val BRIGHTNESS = "esp.param.brightness"
    const val HUE = "esp.param.hue"
    const val SATURATION = "esp.param.saturation"
    const val CCT = "esp.param.cct"
    const val TEMPERATURE = "esp.param.temperature"
    const val TIMEZONE = "esp.param.tz"
    const val REBOOT = "esp.param.reboot"
    const val FACTORY_RESET = "esp.param.factory-reset"
    const val WIFI_RESET = "esp.param.wifi-reset"

    const val SYSTEM_SERVICE = "esp.service.system"
    const val TIME_SERVICE = "esp.service.time"
    const val OTA_SERVICE = "esp.service.ota"

    /** Parameters that start an action when set to true. */
    val TRIGGER_TYPES = setOf(REBOOT, FACTORY_RESET, WIFI_RESET)
}

/** Decides how a parameter is presented. The rules follow those of the official phone app. */
fun controlOf(param: RmParam): ParamControl {
    val ui = param.uiType
    val type = param.type
    return when {
        ui == "esp.ui.hidden" -> ParamControl.Hidden
        !param.writable -> ParamControl.ReadOnly
        type == RmTypes.NAME -> ParamControl.TextInput
        type == RmTypes.POWER || ui == "esp.ui.toggle" -> ParamControl.Toggle
        type == RmTypes.BRIGHTNESS -> ParamControl.Slider(0f, 100f, 1f)
        type == RmTypes.SATURATION -> ParamControl.Slider(0f, 100f, 1f)
        type == RmTypes.HUE || ui == "esp.ui.hue-slider" || ui == "esp.ui.hue-circle" ->
            ParamControl.Slider(0f, 360f, 1f)
        type == RmTypes.CCT || ui == "esp.ui.cct-slider" -> numericSlider(param, 2700f, 6500f, 100f)
        ui == "esp.ui.slider" -> numericSlider(param, 0f, 100f, 1f)
        ui == "esp.ui.dropdown" -> ParamControl.Dropdown(param.dropdownValues())
        ui == "esp.ui.text" -> ParamControl.TextInput
        param.dataType == "bool" -> ParamControl.Toggle
        param.dataType == "int" || param.dataType == "float" ->
            if (param.bound("min") != null && param.bound("max") != null) numericSlider(param, 0f, 100f, 1f)
            else ParamControl.TextInput
        else -> ParamControl.TextInput
    }
}

private fun numericSlider(param: RmParam, defaultMin: Float, defaultMax: Float, defaultStep: Float): ParamControl.Slider {
    val min = param.bound("min")?.toFloat() ?: defaultMin
    val max = param.bound("max")?.toFloat() ?: defaultMax
    val step = param.bound("step")?.takeIf { it > 0 }?.toFloat() ?: defaultStep
    return ParamControl.Slider(min, maxOf(max, min), step)
}

/** The label of a parameter: Chinese for the standard ones, the name the firmware gives otherwise. */
fun labelOf(param: RmParam): String = when (param.type) {
    RmTypes.NAME -> "名称"
    RmTypes.POWER -> "电源"
    RmTypes.BRIGHTNESS -> "亮度"
    RmTypes.HUE -> "色相"
    RmTypes.SATURATION -> "饱和度"
    RmTypes.CCT -> "色温 (K)"
    RmTypes.TEMPERATURE -> "温度"
    RmTypes.REBOOT -> "重启"
    RmTypes.FACTORY_RESET -> "恢复出厂设置"
    RmTypes.WIFI_RESET -> "清除 Wi-Fi 配置"
    else -> param.name
}

/** A parameter value as text. */
fun formatValue(value: Any?): String = when (value) {
    null -> "—"
    is Boolean -> if (value) "开" else "关"
    is Float, is Double -> {
        val number = (value as Number).toDouble()
        if (number.isFinite() && number == Math.floor(number)) number.toLong().toString() else number.toString()
    }
    else -> value.toString()
}

/** One row per parameter, with the control that fits its type. */
@Composable
fun ParamRow(param: RmParam, value: Any?, enabled: Boolean, onChange: (Any?) -> Unit) {
    when (val control = controlOf(param)) {
        ParamControl.Hidden -> Unit
        ParamControl.Toggle -> Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled) { onChange(!(value == true)) },
        ) {
            Text(labelOf(param), modifier = Modifier.weight(1f).padding(vertical = 8.dp))
            Switch(checked = value == true, onCheckedChange = { onChange(it) }, enabled = enabled)
        }
        is ParamControl.Slider -> SliderRow(param, control, value, enabled, onChange)
        is ParamControl.Dropdown -> DropdownRow(param, control, value, enabled, onChange)
        ParamControl.TextInput -> TextInputRow(param, value, enabled, onChange)
        ParamControl.ReadOnly -> Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(labelOf(param), modifier = Modifier.weight(1f))
            Text(formatValue(value), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SliderRow(
    param: RmParam,
    control: ParamControl.Slider,
    value: Any?,
    enabled: Boolean,
    onChange: (Any?) -> Unit,
) {
    // The position while dragging; the cloud is only told once the finger is lifted.
    var dragging by remember(param) { mutableStateOf<Float?>(null) }
    val current = (value as? Number)?.toFloat() ?: control.min
    val shown = (dragging ?: current).coerceIn(control.min, control.max)
    val steps = ((control.max - control.min) / control.step).toInt() - 1

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row {
            Text(labelOf(param), modifier = Modifier.weight(1f))
            Text(formatValue(shown), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = shown,
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                val picked = dragging
                dragging = null
                val snapped = control.min + Math.round((picked ?: current) - control.min) / control.step * control.step
                onChange(if (param.dataType == "float") snapped else snapped.toInt())
            },
            valueRange = control.min..control.max,
            steps = steps.coerceAtLeast(0),
            enabled = enabled,
        )
    }
}

@Composable
private fun DropdownRow(
    param: RmParam,
    control: ParamControl.Dropdown,
    value: Any?,
    enabled: Boolean,
    onChange: (Any?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled && control.options.isNotEmpty()) { open = true }
            .padding(vertical = 12.dp),
    ) {
        Text(labelOf(param), modifier = Modifier.weight(1f))
        Text(formatValue(value), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(labelOf(param)) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(control.options) { option ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onChange(option)
                                    open = false
                                },
                        ) {
                            RadioButton(selected = option == value, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Text(option?.toString() ?: "—")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun TextInputRow(param: RmParam, value: Any?, enabled: Boolean, onChange: (Any?) -> Unit) {
    // Start from the value of the cloud whenever it changes, so that typing is not overwritten.
    var text by remember(param, value) { mutableStateOf(value?.toString().orEmpty()) }
    var edited by remember(param, value) { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                edited = true
            },
            label = { Text(labelOf(param)) },
            singleLine = true,
            enabled = enabled,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        TextButton(
            onClick = { onChange(text.trim()) },
            enabled = enabled && edited && text.isNotBlank(),
        ) { Text("保存") }
    }
}
