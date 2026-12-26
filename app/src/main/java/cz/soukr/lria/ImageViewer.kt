package cz.soukr.lria

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Jedna fotka v prohlížeči; [findings] se kreslí jako červené rámečky. */
class ViewerItem(val file: File, val title: String, val findings: List<DamageCheck.Finding> = emptyList())

enum class Zoom(val label: String) { FIT("Fit"), HALF("50 %"), FULL("100 %") }

/** Otevřená fotka: rozměry ve směru, jak leží na senzoru, a kreslení libovolného výřezu. */
private interface Picture {
    val width: Int
    val height: Int
    val orientation: Int
    val note: String
    fun render(left: Int, top: Int, w: Int, h: Int, step: Int, marks: Boolean): Bitmap?
    fun close() {}
}

private class RawPicture(private val item: ViewerItem, private val raw: DamageCheck.Raw, override val orientation: Int) : Picture {
    override val width = raw.width
    override val height = raw.pixels.size / raw.width
    override val note = "Drawn from sensor data · colours approximate"
    private val white = DamagePicture.white(raw)

    override fun render(left: Int, top: Int, w: Int, h: Int, step: Int, marks: Boolean): Bitmap {
        val p = DamagePicture.region(raw, left, top, w, h, step, white, if (marks) item.findings else emptyList())
        return Bitmap.createBitmap(p.argb, p.width, p.height, Bitmap.Config.ARGB_8888)
    }
}

private class JpegPicture(private val decoder: BitmapRegionDecoder, override val orientation: Int) : Picture {
    override val width = decoder.width
    override val height = decoder.height
    override val note = "JPG"
    override fun render(left: Int, top: Int, w: Int, h: Int, step: Int, marks: Boolean): Bitmap? =
        decoder.decodeRegion(Rect(left, top, left + w, top + h), BitmapFactory.Options().apply { inSampleSize = step })
    override fun close() = decoder.recycle()
}

private fun open(item: ViewerItem): Pair<Picture?, String> = try {
    val orientation = ExifReader.thumbnail(LocalFileSource(item.file))?.orientation ?: 1
    when (item.file.extension.lowercase()) {
        "jpg", "jpeg" -> JpegPicture(BitmapRegionDecoder.newInstance(item.file.path), orientation) to ""
        else -> RawPicture(item, DamageCheck.load(item.file), orientation) to ""
    }
} catch (e: DamageCheck.Unsupported) {
    null to "Cannot draw this photo: ${e.message}"
} catch (e: Exception) {
    null to "Cannot read this file (${e.javaClass.simpleName})."
} catch (e: OutOfMemoryError) {
    null to "Not enough memory to draw this photo."
}

private fun turned(orientation: Int) = orientation == 6 || orientation == 8

/** Posun prstem na obrazovce přepočtený do souřadnic senzoru (snímek na výšku je otočený). */
private fun toSensor(d: Offset, orientation: Int) = when (orientation) {
    3 -> Offset(-d.x, -d.y)
    6 -> Offset(d.y, -d.x)
    8 -> Offset(-d.y, d.x)
    else -> d
}

internal fun Bitmap.turn(orientation: Int): Bitmap {
    val degrees = when (orientation) { 3 -> 180f; 6 -> 90f; 8 -> -90f; else -> return this }
    return Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees) }, true)
}

/**
 * Prohlížeč přes celý displej: Fit / 50 % / 100 %, posun prstem, dvojklepnutí přepne Fit a 100 %. ARW se kreslí ze
 * senzorových dat (vložený náhled foťáku by poškození neukázal). Jen prohlížení, nic se nemění ani nemaže.
 */
@Composable
fun ImageViewer(items: List<ViewerItem>, start: Int, startZoom: Zoom = Zoom.FIT, onClose: () -> Unit) {
    var index by remember { mutableIntStateOf(start.coerceIn(0, items.lastIndex)) }
    var zoom by remember { mutableStateOf(startZoom) }
    var marks by remember { mutableStateOf(true) }
    val item = items[index]
    var picture by remember { mutableStateOf<Picture?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var center by remember { mutableStateOf(Offset.Zero) }
    var view by remember { mutableStateOf(IntSize.Zero) }
    var drag by remember { mutableStateOf(Offset.Zero) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(index) {
        loading = true; problem = null; shown = null
        picture?.close(); picture = null
        val (p, why) = withContext(Dispatchers.IO) { open(item) }
        picture = p
        problem = why.ifEmpty { null }
        if (p != null) {
            val f = item.findings.firstOrNull()
            center = if (f != null) Offset((f.pixel % p.width + f.length / 2f).coerceAtMost(p.width.toFloat()), (f.pixel / p.width).toFloat())
            else Offset(p.width / 2f, p.height / 2f)
        }
        loading = false
    }
    DisposableEffect(Unit) { onDispose { picture?.close() } }

    LaunchedEffect(picture, zoom, center, view, marks) {
        val p = picture ?: return@LaunchedEffect
        if (view.width == 0 || view.height == 0) return@LaunchedEffect
        val bitmap = withContext(Dispatchers.Default) {
            runCatching {
                // Velikost výřezu na obrazovce ve směru senzoru.
                val vw = if (turned(p.orientation)) view.height else view.width
                val vh = if (turned(p.orientation)) view.width else view.height
                if (zoom == Zoom.FIT) {
                    val needed = maxOf(p.width.toFloat() / vw, p.height.toFloat() / vh)
                    var step = 2
                    while (step < needed) step *= 2
                    p.render(0, 0, p.width, p.height, step, marks)
                } else {
                    val step = if (zoom == Zoom.HALF) 2 else 1
                    val w = minOf(vw * step, p.width) / 2 * 2
                    val h = minOf(vh * step, p.height) / 2 * 2
                    val left = (center.x - w / 2f).toInt().coerceIn(0, p.width - w) / 2 * 2
                    val top = (center.y - h / 2f).toInt().coerceIn(0, p.height - h) / 2 * 2
                    p.render(left, top, w, h, step, marks)
                }?.turn(p.orientation)
            }.getOrNull()
        }
        shown = bitmap
        drag = Offset.Zero
    }

    /** Střed smí jen tam, kam až výřez dosáhne, ať se po tažení na okraji „nedluží“ vzdálenost. */
    fun moveBy(screen: Offset) {
        val p = picture ?: return
        val step = if (zoom == Zoom.HALF) 2f else 1f
        val vw = (if (turned(p.orientation)) view.height else view.width) * step
        val vh = (if (turned(p.orientation)) view.width else view.height) * step
        val d = toSensor(screen, p.orientation)
        fun limit(v: Float, window: Float, size: Int) =
            if (window >= size) size / 2f else v.coerceIn(window / 2, size - window / 2)
        val next = Offset(limit(center.x - d.x * step, vw, p.width), limit(center.y - d.y * step, vh, p.height))
        if (next == center) drag = Offset.Zero else center = next
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        MaterialTheme(colorScheme = darkColorScheme()) {
            Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        Text(item.title, color = Color.White, style = MaterialTheme.typography.titleSmall)
                        Text(picture?.note.orEmpty(), color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                    }
                    Text("${index + 1} of ${items.size}", color = Color.LightGray, modifier = Modifier.padding(end = 12.dp))
                }
                Box(
                    Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { view = it }
                        .pointerInput(zoom, picture) {
                            if (zoom != Zoom.FIT) detectDragGestures(
                                onDragEnd = { moveBy(drag) },
                                onDragCancel = { drag = Offset.Zero },
                            ) { change, amount -> change.consume(); drag += amount }
                        }
                        .pointerInput(zoom, picture) {
                            detectTapGestures(onDoubleTap = { zoom = if (zoom == Zoom.FIT) Zoom.FULL else Zoom.FIT })
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val bitmap = shown
                    when {
                        problem != null -> Text(problem!!, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
                        loading || bitmap == null -> CircularProgressIndicator()
                        else -> {
                            val image = remember(bitmap) { bitmap.asImageBitmap() }
                            Canvas(Modifier.fillMaxSize()) {
                                // Fit: zmenšit na okno. 50 a 100 %: bod obrazu = bod displeje.
                                val k = if (zoom == Zoom.FIT) minOf(size.width / image.width, size.height / image.height) else 1f
                                val w = (image.width * k).toInt()
                                val h = (image.height * k).toInt()
                                drawImage(
                                    image, dstSize = IntSize(w, h),
                                    dstOffset = IntOffset(((size.width - w) / 2 + drag.x).toInt(), ((size.height - h) / 2 + drag.y).toInt()),
                                )
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    Zoom.entries.forEach { z -> FilterChip(selected = zoom == z, onClick = { zoom = z }, label = { Text(z.label) }) }
                    if (item.findings.isNotEmpty()) FilterChip(selected = marks, onClick = { marks = !marks }, label = { Text("Marks") })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { index-- }, enabled = index > 0) { Text("‹ Previous") }
                    TextButton(onClick = { index++ }, enabled = index < items.lastIndex) { Text("Next ›") }
                }
            }
        }
    }
}
