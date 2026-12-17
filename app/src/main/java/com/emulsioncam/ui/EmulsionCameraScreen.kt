// Change the package to match your app.
package com.emulsioncam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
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

private val Amber = Color(0xFFE8883A)

@Composable
fun EmulsionCameraScreen(
    settings: CameraSettings,
    limits: CameraLimits,
    saving: Boolean,
    onChange: (CameraSettings) -> Unit,
    onShutter: () -> Unit,
    preview: @Composable (Modifier) -> Unit,
) {
    var cameraTab by remember { mutableStateOf(false) }
    MaterialTheme(colorScheme = darkColorScheme(primary = Amber)) {
        Surface(color = Color.Black, contentColor = Color.White) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                preview(Modifier.fillMaxWidth().weight(1f))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    FILM_STOCKS.forEachIndexed { i, name ->
                        Tab(name, i == settings.stock) { onChange(settings.copy(stock = i)) }
                    }
                }
                Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(20.dp)) {
                    Tab("FILM", !cameraTab) { cameraTab = false }
                    Tab("CAMERA", cameraTab) { cameraTab = true }
                }
                Column(
                    Modifier.height(180.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                ) {
                    if (!cameraTab) {
                        Control("Halation", settings.halation) { onChange(settings.copy(halation = it)) }
                        Control("Softness", settings.blur) { onChange(settings.copy(blur = it)) }
                        Control("Grain size", settings.grain) { onChange(settings.copy(grain = it)) }
                        Control("Grain amount", settings.crystal) { onChange(settings.copy(crystal = it)) }
                        Control("Development", settings.chemical) { onChange(settings.copy(chemical = it)) }
                    } else {
                        CameraControls(settings, limits, onChange)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    Arrangement.SpaceBetween, Alignment.CenterVertically,
                ) {
                    Row(Modifier.width(132.dp), Arrangement.spacedBy(6.dp)) {
                        listOf(0.5f to ".5", 1f to "1×", 5f to "5×").forEach { (zoom, name) ->
                            Box(
                                Modifier.size(40.dp).clip(CircleShape)
                                    .background(if (zoom == settings.lens) Amber else Color(0xFF222222))
                                    .clickable { onChange(settings.copy(lens = zoom)) },
                                contentAlignment = Alignment.Center,
                            ) { Text(name, fontSize = 13.sp) }
                        }
                    }
                    Box(
                        Modifier.size(72.dp).border(3.dp, Color.White, CircleShape).padding(7.dp)
                            .clip(CircleShape).background(if (saving) Amber else Color.White)
                            .clickable(enabled = !saving, onClickLabel = "Take photo") { onShutter() }
                    )
                    Text(if (saving) "Developing…" else "", Modifier.width(132.dp), fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun Tab(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label, Modifier.clickable(onClick = onClick).padding(vertical = 8.dp),
        fontSize = 12.sp, letterSpacing = 1.sp, color = if (selected) Amber else Color(0xFF777270),
    )
}

@Composable
private fun CameraControls(
    settings: CameraSettings, limits: CameraLimits, onChange: (CameraSettings) -> Unit,
) {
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
    Row(Modifier.height(36.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(104.dp), fontSize = 12.sp, color = Color(0xFFBDB6B0))
        Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range)
    }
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
