// Change the package to match your app.
package com.emulsioncam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

val FILM_STOCKS = listOf("CINE 800T", "VISION3 500T", "PORTRA 400", "TRI-X 400", "KODACHROME 64")

data class CameraSettings(
    val stock: Int = 0,
    val lens: Float = 1f,
    val manualExposure: Boolean = false,
    val iso: Int = 400,
    val shutterNs: Long = 16_666_667,
    val autoWb: Boolean = true,
    val kelvin: Int = 3200,
    val evSteps: Int = 0,
    val grain: Float = 0.5f,
    val crystal: Float = 0.5f,
    val halation: Float = 0.5f,
    val chemical: Float = 0.5f,
    val blur: Float = 0.2f,
)

/** Take these from CameraCharacteristics for the active lens. */
data class CameraLimits(
    val iso: IntRange,
    val shutterNs: LongRange,
    val evSteps: IntRange,
    val evStep: Float,
)

@Composable
fun EmulsionCameraScreen(
    settings: CameraSettings,
    limits: CameraLimits,
    saving: Boolean,
    onChange: (CameraSettings) -> Unit,
    onShutter: () -> Unit,
    preview: @Composable (Modifier) -> Unit,
) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFFF6A3D))) {
        Surface(color = Color.Black, contentColor = Color.White) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                preview(Modifier.fillMaxWidth().weight(1f))

                Column(
                    Modifier.height(260.dp).verticalScroll(rememberScrollState())
                        .background(Color(0xFF120C0A)).padding(horizontal = 16.dp)
                ) {
                    Chips(FILM_STOCKS.indices.toList(), settings.stock, { FILM_STOCKS[it] }) {
                        onChange(settings.copy(stock = it))
                    }
                    Toggle("Manual exposure", settings.manualExposure) {
                        onChange(settings.copy(manualExposure = it))
                    }
                    if (settings.manualExposure) {
                        LogControl("ISO ${settings.iso}", settings.iso.toDouble(),
                            limits.iso.first.toDouble(), limits.iso.last.toDouble()) {
                            onChange(settings.copy(iso = it.roundToInt()))
                        }
                        val s = settings.shutterNs / 1e9
                        val label = if (s < 1) "1/${(1 / s).roundToInt()}" else "%.1f".format(s)
                        LogControl("Shutter $label s", settings.shutterNs.toDouble(),
                            limits.shutterNs.first.toDouble(), limits.shutterNs.last.toDouble()) {
                            onChange(settings.copy(shutterNs = it.toLong()))
                        }
                    } else {
                        // Camera2 ignores EV compensation while auto exposure is off.
                        Control("EV %+.1f".format(settings.evSteps * limits.evStep),
                            settings.evSteps.toFloat(),
                            limits.evSteps.first.toFloat()..limits.evSteps.last.toFloat()) {
                            onChange(settings.copy(evSteps = it.roundToInt()))
                        }
                    }
                    Toggle("Auto white balance", settings.autoWb) {
                        onChange(settings.copy(autoWb = it))
                    }
                    if (!settings.autoWb) {
                        Control("WB ${settings.kelvin} K", settings.kelvin.toFloat(), 2000f..10000f) {
                            onChange(settings.copy(kelvin = (it / 50).roundToInt() * 50))
                        }
                    }
                    Control("Grain", settings.grain) { onChange(settings.copy(grain = it)) }
                    Control("Crystal size", settings.crystal) { onChange(settings.copy(crystal = it)) }
                    Control("Halation", settings.halation) { onChange(settings.copy(halation = it)) }
                    Control("Chemical", settings.chemical) { onChange(settings.copy(chemical = it)) }
                    Control("Emulsion blur", settings.blur) { onChange(settings.copy(blur = it)) }
                }

                Column(
                    Modifier.fillMaxWidth().padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Chips(listOf(0.5f, 1f, 5f), settings.lens, { "${it}x" }) {
                        onChange(settings.copy(lens = it))
                    }
                    Button(onClick = onShutter, enabled = !saving) {
                        Text(if (saving) "Developing…" else "SHUTTER")
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> Chips(items: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach {
            FilterChip(selected = it == selected, onClick = { onPick(it) }, label = { Text(label(it)) })
        }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Control(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    onChange: (Float) -> Unit,
) {
    Text(label, style = MaterialTheme.typography.labelMedium)
    Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range)
}

@Composable
private fun LogControl(
    label: String, value: Double, min: Double, max: Double, onChange: (Double) -> Unit,
) {
    val span = ln(max / min)
    Control(label, (ln(value / min) / span).toFloat()) {
        onChange(min * (max / min).pow(it.toDouble()))
    }
}
