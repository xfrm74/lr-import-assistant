package cz.soukr.lria

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material3.OutlinedIconToggleButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Náhledy souborů z karty pro výběr dnů. Karta se jen čte: miniatura je JPEG vložený v souboru
 * (EXIF IFD1 u JPG a RAW, u RAF v jeho vloženém JPEGu), takže se z každého souboru čte jen hlavička
 * a pár desítek KB. U videa se vezme první snímek. Čtení je omezené na pár vláken, ať nezahltí čtečku.
 */
internal object ThumbView {
    /** Velké náhledy: 2 vedle sebe (půl šířky obrazovky), větší rozlišení, celý snímek bez ořezu. */
    var big by mutableStateOf(false)

    /** Automatické vyvážení jasu ([AutoLevels]), ať je vidět, co je na podexponovaných snímcích. */
    var auto by mutableStateOf(false)
}

internal object ThumbLoader {
    // Cache podle velikosti v bajtech: velké náhledy jsou několikrát těžší než malé.
    private val cache = object : LruCache<String, ImageBitmap>(96 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    private val failed = ConcurrentHashMap.newKeySet<String>()

    private fun key(file: SourceFile, big: Boolean, auto: Boolean) =
        file.relativePath + (if (big) "|b" else "") + (if (auto) "|a" else "")

    @OptIn(ExperimentalCoroutinesApi::class)
    private val dispatcher = Dispatchers.IO.limitedParallelism(3)

    fun cached(file: SourceFile, big: Boolean = false, auto: Boolean = false): ImageBitmap? = cache.get(key(file, big, auto))

    fun clear() {
        cache.evictAll()
        failed.clear()
    }

    /** `null`, když soubor miniaturu nemá nebo ji nejde přečíst (zobrazí se zástupný obrázek). */
    suspend fun load(file: SourceFile, big: Boolean = false, auto: Boolean = false): ImageBitmap? {
        cache.get(key(file, big, auto))?.let { return it }
        if (file.relativePath in failed) return null
        if (auto) {
            val plain = load(file, big, false) ?: return null
            val enhanced = withContext(dispatcher) { enhance(plain) }
            cache.put(key(file, big, true), enhanced)
            return enhanced
        }
        val image = withContext(dispatcher) {
            try { decode(file, big)?.asImageBitmap() } catch (e: Exception) { null }
        }
        if (image != null) cache.put(key(file, big, false), image) else failed += file.relativePath
        return image
    }

    private fun enhance(image: ImageBitmap): ImageBitmap {
        val src = image.asAndroidBitmap()
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(out.width * out.height)
        out.getPixels(px, 0, out.width, 0, 0, out.width, out.height)
        AutoLevels.equalize(px)
        out.setPixels(px, 0, out.width, 0, 0, out.width, out.height)
        return out.asImageBitmap()
    }

    private fun decode(file: SourceFile, big: Boolean): Bitmap? {
        val ext = file.extension.lowercase()
        if (Media.isVideo(ext)) return videoFrame(file.source)
        val thumb = ExifReader.thumbnail(file.source)
        if (thumb != null) {
            val options = BitmapFactory.Options().apply { inSampleSize = if (thumb.jpeg.size > 600_000) (if (big) 2 else 4) else 1 }
            BitmapFactory.decodeByteArray(thumb.jpeg, 0, thumb.jpeg.size, options)?.let { return rotate(it, thumb.orientation) }
        }
        if (ext == "jpg" || ext == "jpeg") {
            // JPEG bez vložené miniatury: zmenšené dekódování (čte celý soubor, proto až jako záloha).
            val options = BitmapFactory.Options().apply { inSampleSize = 8 }
            return file.source.openStream().use { BitmapFactory.decodeStream(it, null, options) }
        }
        return null
    }

    private fun videoFrame(source: FileSource): Bitmap? {
        val reader = source.openReader()
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(object : MediaDataSource() {
                override fun getSize(): Long = reader.length
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                    if (position >= reader.length) return -1
                    val n = minOf(size.toLong(), reader.length - position).toInt()
                    val tmp = ByteArray(n)
                    reader.seek(position)
                    reader.readFully(tmp)
                    System.arraycopy(tmp, 0, buffer, offset, n)
                    return n
                }
                override fun close() {}
            })
            retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 160)
        } finally {
            retriever.release()
            reader.close()
        }
    }

    /** EXIF Orientation 1–8 → otočení/zrcadlení bitmapy. */
    private fun rotate(bitmap: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            2 -> m.postScale(-1f, 1f)
            3 -> m.postRotate(180f)
            4 -> m.postScale(1f, -1f)
            5 -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            6 -> m.postRotate(90f)
            7 -> { m.postRotate(-90f); m.postScale(-1f, 1f) }
            8 -> m.postRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    }
}

private val DAY_FORMAT = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)

/** Kolik náhledů se ukáže u každého dne, než se klepne na „…more“ (méně čtení z karty = rychlejší okno). */
internal const val PREVIEW_PER_DAY = 6

/** Dvě čtvercová tlačítka se symbolem: velké náhledy a automatický jas. */
@Composable
internal fun ThumbOptions() {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SquareToggle(ThumbView.big, ZoomIn, "Large thumbnails") { ThumbView.big = !ThumbView.big }
        SquareToggle(ThumbView.auto, Brightness, "Auto brightness") { ThumbView.auto = !ThumbView.auto }
    }
}

@Composable
private fun SquareToggle(on: Boolean, icon: ImageVector, label: String, onClick: () -> Unit) {
    OutlinedIconToggleButton(checked = on, onCheckedChange = { onClick() }, shape = MaterialTheme.shapes.small) {
        Icon(icon, contentDescription = label)
    }
}

private fun symbol(name: String, path: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()

/** Lupa s plusem a slunce; v základní sadě ikon Materialu nejsou. */
private val ZoomIn = symbol(
    "zoom_in",
    "M15.5,14h-0.79l-0.28,-0.27C15.41,12.59 16,11.11 16,9.5 16,5.91 13.09,3 9.5,3S3,5.91 3,9.5 5.91,16 9.5,16" +
        "c1.61,0 3.09,-0.59 4.23,-1.57l0.27,0.28v0.79l5,4.99L20.49,19l-4.99,-5zM9.5,14C7.01,14 5,11.99 5,9.5S7.01,5 9.5,5" +
        " 14,7.01 14,9.5 11.99,14 9.5,14zM12,10h-2v2H9v-2H7V9h2V7h1v2h2v1z",
)
private val Brightness = symbol(
    "brightness",
    "M20,15.31L23.31,12 20,8.69V4h-4.69L12,0.69 8.69,4H4v4.69L0.69,12 4,15.31V20h4.69L12,23.31 15.31,20H20v-4.69z" +
        "M12,18V6c3.31,0 6,2.69 6,6s-2.69,6 -6,6z",
)

/** Mřížka náhledů, kterou plní [daySections]. */
@Composable
internal fun ThumbGrid(modifier: Modifier, content: LazyGridScope.() -> Unit) {
    LazyVerticalGrid(
        columns = if (ThumbView.big) GridCells.Fixed(2) else GridCells.Adaptive(96.dp),
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = content,
    )
}

/**
 * Dny s náhledy v mřížce: záhlaví dne a prvních [limit] položek (`null` = všechny). Zbytek dne se rozbalí
 * klepnutím na „…more" / „Show less" u data dne ([expanded] a [onExpand] drží okno, aby stav přežil
 * posun mřížky). S [checked] a [onToggle] je u dne zaškrtávátko a klepnutí na náhled přepne den;
 * s [onToggleMonth] je navíc nad prvním dnem každého měsíce řádek, který přepne celý měsíc.
 * Bez toho je přehled jen k prohlížení. Každý náhled je vlastní položka mřížky, takže se načítají
 * jen ty na obrazovce.
 */
internal fun LazyGridScope.daySections(
    days: List<Day>,
    limit: Int?,
    expanded: Set<LocalDate> = emptySet(),
    onExpand: (LocalDate) -> Unit = {},
    checked: Set<LocalDate>? = null,
    onToggle: ((LocalDate) -> Unit)? = null,
    onToggleMonth: ((List<LocalDate>) -> Unit)? = null,
    /** Popisek pod náhledem (název souboru); `null` = bez popisku. */
    label: ((PhotoGroup) -> String)? = null,
    /** Klepnutí na náhled v přehledu (bez zaškrtávání). */
    onOpen: ((PhotoGroup) -> Unit)? = null,
) {
    var month: YearMonth? = null
    days.forEach { day ->
        val ym = YearMonth.from(day.date)
        if (onToggleMonth != null && checked != null && ym != month) {
            val inMonth = days.filter { YearMonth.from(it.date) == ym }
            item(key = "month-$ym", span = { GridItemSpan(maxLineSpan) }) {
                MonthHeader(ym, inMonth, checked) { onToggleMonth(inMonth.map { it.date }) }
            }
        }
        month = ym
        val open = limit == null || day.date in expanded
        val shown = if (open) day.groups else day.groups.take(limit!!)
        val extra = if (limit == null) 0 else (day.groups.size - limit).coerceAtLeast(0)
        item(key = "day-${day.date}", span = { GridItemSpan(maxLineSpan) }) {
            DayHeader(
                day, checked?.let { day.date in it }, onToggle?.let { t -> { t(day.date) } },
                more = if (extra > 0) (if (open) "Show less" else "…more (${Fmt.num(extra)})") else null,
                onMore = { onExpand(day.date) },
            )
        }
        val dimmed = checked != null && day.date !in checked
        items(shown, key = { it.lead.relativePath }) { group ->
            val tap: (() -> Unit)? = onToggle?.let { t -> { t(day.date) } } ?: onOpen?.let { o -> { o(group) } }
            if (label == null) Thumb(group, dimmed, tap) else Column {
                Thumb(group, dimmed, tap)
                Text(
                    label(group), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val MONTH_FORMAT = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)

/** Řádek nad prvním dnem měsíce: volba celého měsíce (zaškrtnuto = všechny dny, částečně = některé). */
@Composable
private fun MonthHeader(month: YearMonth, days: List<Day>, checked: Set<LocalDate>, onToggle: () -> Unit) {
    val on = days.count { it.date in checked }
    val state = when (on) {
        0 -> ToggleableState.Off
        days.size -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp).clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TriStateCheckbox(state = state, onClick = null, modifier = Modifier.padding(12.dp))
        Column {
            Text(month.format(MONTH_FORMAT), style = MaterialTheme.typography.titleMedium)
            Text(
                "Whole month · ${days.size} " + (if (days.size == 1) "day" else "days") +
                    " · ${Fmt.num(days.sumOf { it.fileCount })} files · ${Bytes.format(days.sumOf { it.bytes })}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
}

/**
 * Výběr dnů s náhledy, podobně jako importní okno Lightroomu: fotky po dnech (nejnovější nahoře),
 * u každého dne zaškrtávátko, nahoře „All" a „None". Klepnutí na náhled přepne celý jeho den.
 * [onApply] dostane zvolené dny.
 */
@Composable
internal fun DayPickerDialog(
    prep: Prepared,
    initial: Set<LocalDate>?,
    onApply: (days: Set<LocalDate>) -> Unit,
    onClose: () -> Unit,
) {
    val days = remember(prep) { DayGroups.build(prep.metas) }
    val allDates = remember(days) { days.map { it.date }.toSet() }
    // Zaškrtnutí je mimo okno (Session): po otočení displeje se okno staví znovu a nesmí skočit zpět na všechny dny.
    val checked = Session.draftDays?.takeIf { it.signature == prep.signature }?.days ?: initial?.intersect(allDates) ?: allDates
    fun check(dates: Set<LocalDate>) { Session.draftDays = PickedDays(prep.signature, dates) }
    val expanded = Session.draftExpanded
    DisposableEffect(prep) { onDispose { ThumbLoader.clear() } }

    fun toggle(date: LocalDate) {
        // Čte se čerstvý stav, ne hodnota z poslední kompozice.
        val now = Session.draftDays?.takeIf { it.signature == prep.signature }?.days ?: checked
        check(if (date in now) now - date else now + date)
    }

    val chosen = days.filter { it.date in checked }
    val chosenFiles = chosen.sumOf { it.fileCount }
    val chosenBytes = chosen.sumOf { it.bytes }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close") }
                    Column(Modifier.weight(1f)) {
                        Text("Choose days", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "${checked.size} of ${days.size} days · ${Fmt.num(chosenFiles)} files · ${Bytes.format(chosenBytes)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ThumbOptions()
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { check(allDates) }) { Text("All") }
                    OutlinedButton(onClick = { check(emptySet()) }) { Text("None") }
                }
                ThumbGrid(Modifier.weight(1f).fillMaxWidth()) {
                    daySections(
                        days, limit = PREVIEW_PER_DAY, expanded = expanded,
                        onExpand = { Session.draftExpanded = if (it in expanded) expanded - it else expanded + it },
                        checked = checked, onToggle = ::toggle,
                        onToggleMonth = { dates -> check(DayGroups.toggleMonth(checked, dates)) },
                    )
                }
                Button(
                    onClick = { onApply(checked) },
                    enabled = checked.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                ) {
                    Text(
                        if (checked.isEmpty()) "Select at least one day"
                        else "Use ${Fmt.num(chosenFiles)} files · ${Bytes.format(chosenBytes)}",
                    )
                }
            }
        }
    }
}

@Composable
private fun DayHeader(day: Day, checked: Boolean?, onToggle: (() -> Unit)?, more: String?, onMore: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().let { if (onToggle != null) it.clickable(onClick = onToggle) else it }.padding(top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (checked != null) Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(12.dp))
        Column(Modifier.weight(1f).padding(start = if (checked == null) 8.dp else 0.dp)) {
            Text(day.date.format(DAY_FORMAT), style = MaterialTheme.typography.titleSmall)
            Text(
                "${Fmt.num(day.fileCount)} files · ${Bytes.format(day.bytes)}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (more != null) TextButton(onClick = onMore) { Text(more) }
    }
}

@Composable
private fun Thumb(group: PhotoGroup, dimmed: Boolean, onClick: (() -> Unit)?) {
    val file = group.lead
    val big = ThumbView.big
    val auto = ThumbView.auto
    var image by remember(file.relativePath, big, auto) { mutableStateOf(ThumbLoader.cached(file, big, auto)) }
    LaunchedEffect(file.relativePath, big, auto) { if (image == null) image = ThumbLoader.load(file, big, auto) }
    Box(
        Modifier.aspectRatio(1f).clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .alpha(if (dimmed) 0.35f else 1f)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
    ) {
        image?.let { Image(it, contentDescription = file.name, contentScale = if (big) ContentScale.Fit else ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        if (group.isVideo) {
            Icon(
                Icons.Default.PlayArrow, contentDescription = "Video", tint = Color.White,
                modifier = Modifier.align(Alignment.Center).size(28.dp).background(Color.Black.copy(alpha = 0.45f), MaterialTheme.shapes.extraLarge),
            )
        }
        // Přípony souboru či dvojice (RAF+JPG), ať je vidět, co se skutečně ukládá.
        Text(
            group.kinds.uppercase(Locale.ROOT), color = Color.White, fontSize = 11.sp, maxLines = 1,
            modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}
