package com.nsjzj.privategallery

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ThumbnailUtils
import android.util.Size
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.Image as ImageIcon
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.FileOutputStream
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class VaultItem(
    val id: String, val name: String, val mimeType: String, val size: Long, val addedAt: Long,
    val capturedAt: Long = addedAt, val deletedAt: Long = 0L, val favorite: Boolean = false,
    val width: Int = 0, val height: Int = 0, val albumIds: List<String> = emptyList(),
    val updatedAt: Long = addedAt
) {
    val isVideo get() = mimeType.startsWith("video/")
    val isGif get() = mimeType.equals("image/gif", true) || name.endsWith(".gif", true)
    val isHighResolution get() = width.toLong() * height.toLong() >= 8_000_000L
}
private data class GalleryAlbum(val id: String, val name: String)
private data class ImageEdits(
    val rotation: Float, val crop: String, val brightness: Float, val exposure: Float,
    val contrast: Float, val saturation: Float, val flipH: Boolean, val flipV: Boolean
)

class MainActivity : ComponentActivity() {
    private val preferences by lazy { getSharedPreferences("private_gallery", MODE_PRIVATE) }
    private var mediaItems by mutableStateOf<List<VaultItem>>(emptyList())
    private var albums by mutableStateOf<List<GalleryAlbum>>(emptyList())
    private var notice by mutableStateOf<String?>(null)
    private lateinit var picker: androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        purgeExpiredTrash()
        mediaItems = loadItems()
        albums = loadAlbums()
        picker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) {
            if (it.isNotEmpty()) importSelected(it)
        }
        setContent {
            PrivateGalleryTheme {
                GalleryScreen(
                    mediaItems, albums, notice,
                    onAdd = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                    onTrash = ::moveToTrash, onRestore = ::restoreItem, onDeleteForever = ::deleteForever,
                    onFavorite = ::toggleFavorite, onOpenVideo = ::openVideo, onShare = ::shareItem,
                    onWallpaper = ::setWallpaper, onCopy = ::copyItem, onSaveEdits = ::saveEdits, onExport = ::exportItem,
                    onAddToAlbum = ::addToAlbum, onCreateAlbum = ::createAlbum,
                    onDeleteAlbum = ::deleteAlbum, onClearTrash = ::clearTrash
                )
            }
        }
        handleIncomingShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShare(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleIncomingShare(incoming: Intent?) {
        if (incoming == null) return
        val received = when (incoming.action) {
            Intent.ACTION_SEND -> {
                val uri = incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: incoming.data
                listOfNotNull(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> incoming.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> emptyList()
        }.distinctBy { it.toString() }
        if (received.isNotEmpty()) {
            notice = "وصلت ملفات من التطبيق الآخر. جارٍ حفظها بنسخها الأصلية…"
            importSelected(received)
        }
    }

    private fun importSelected(uris: List<Uri>) {
        notice = "جارٍ حفظ الملفات في المساحة الخاصة…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { copyToVault(uris) }
            mediaItems = loadItems()
            notice = if (result.first > 0) {
                "تم حفظ " + result.first + " ملف. افتحه هنا للتأكد قبل حذف الأصل من الاستوديو." +
                    if (result.second > 0) " تعذّر نسخ " + result.second + " ملف." else ""
            } else "ما قدرنا نحفظ الملفات المحددة. حاول مرة ثانية."
        }
    }

    private fun copyToVault(uris: List<Uri>): Pair<Int, Int> {
        val folder = File(filesDir, "vault").apply { mkdirs() }
        val values = loadItems().toMutableList()
        var copied = 0
        var failed = 0
        uris.forEach { uri ->
            var target: File? = null
            try {
                val mime = contentResolver.getType(uri) ?: "application/octet-stream"
                if (!mime.startsWith("image/") && !mime.startsWith("video/")) {
                    failed++; return@forEach
                }
                val name = displayName(contentResolver, uri)
                val ext = name.substringAfterLast('.', "").takeIf { it.length in 1..8 }
                    ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                    ?: if (mime.startsWith("video/")) "mp4" else "jpg"
                val id = UUID.randomUUID().toString()
                target = File(folder, "$id.$ext")
                val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException()
                input.use { src -> FileOutputStream(target!!).use { out -> src.copyTo(out) } }
                if (target!!.length() == 0L) {
                    target!!.delete(); failed++; return@forEach
                }
                val dims = dimensions(target!!)
                val now = System.currentTimeMillis()
                values.add(VaultItem(
                    id, name.ifBlank { "ملف " + (copied + 1) }, mime, target!!.length(), now,
                    capturedAt(uri, mime).takeIf { it > 0L } ?: now, width = dims.first, height = dims.second
                ))
                copied++
            } catch (_: Exception) {
                target?.delete(); failed++
            }
        }
        saveItems(values)
        return copied to failed
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) return c.getString(i) ?: "ملف"
            }
        }
        return "ملف"
    }

    private fun capturedAt(uri: Uri, mime: String): Long = runCatching {
        val col = if (mime.startsWith("video/")) MediaStore.Video.VideoColumns.DATE_TAKEN
        else MediaStore.Images.ImageColumns.DATE_TAKEN
        contentResolver.query(uri, arrayOf(col), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getLong(c.getColumnIndexOrThrow(col)) else 0L
        } ?: 0L
    }.getOrDefault(0L)

    private fun dimensions(file: File): Pair<Int, Int> {
        if (file.extension.lowercase(Locale.ROOT) in listOf("mp4", "mkv", "webm", "mov", "3gp")) return 0 to 0
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, o)
        return o.outWidth.coerceAtLeast(0) to o.outHeight.coerceAtLeast(0)
    }

    private fun fileFor(item: VaultItem): File {
        val dir = File(filesDir, "vault")
        return dir.listFiles()?.firstOrNull { it.name.startsWith(item.id + ".") } ?: File(dir, item.id)
    }

    private fun loadItems(): MutableList<VaultItem> {
        val array = runCatching { JSONArray(preferences.getString("items", "[]") ?: "[]") }.getOrNull() ?: JSONArray()
        val list = mutableListOf<VaultItem>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val aa = o.optJSONArray("albumIds") ?: JSONArray()
            val item = VaultItem(
                id = o.optString("id"), name = o.optString("name", "ملف"), mimeType = o.optString("mimeType"),
                size = o.optLong("size"), addedAt = o.optLong("addedAt"),
                capturedAt = o.optLong("capturedAt", o.optLong("addedAt")), deletedAt = o.optLong("deletedAt"),
                favorite = o.optBoolean("favorite"), width = o.optInt("width"), height = o.optInt("height"),
                albumIds = (0 until aa.length()).mapNotNull { aa.optString(it).takeIf(String::isNotBlank) },
                updatedAt = o.optLong("updatedAt", o.optLong("addedAt"))
            )
            if (item.id.isNotBlank() && fileFor(item).isFile) list.add(item)
        }
        return list.sortedByDescending { if (it.deletedAt > 0L) it.deletedAt else it.addedAt }.toMutableList()
    }

    private fun saveItems(list: List<VaultItem>) {
        val a = JSONArray()
        list.forEach { item ->
            val aa = JSONArray()
            item.albumIds.forEach { aa.put(it) }
            a.put(JSONObject().put("id", item.id).put("name", item.name).put("mimeType", item.mimeType)
                .put("size", item.size).put("addedAt", item.addedAt).put("capturedAt", item.capturedAt)
                .put("deletedAt", item.deletedAt).put("favorite", item.favorite).put("width", item.width)
                .put("height", item.height).put("albumIds", aa).put("updatedAt", item.updatedAt))
        }
        preferences.edit().putString("items", a.toString()).apply()
    }

    private fun loadAlbums(): List<GalleryAlbum> {
        val a = runCatching { JSONArray(preferences.getString("albums", "[]") ?: "[]") }.getOrNull() ?: JSONArray()
        return (0 until a.length()).mapNotNull {
            val o = a.optJSONObject(it) ?: return@mapNotNull null
            val id = o.optString("id"); val name = o.optString("name")
            if (id.isBlank() || name.isBlank()) null else GalleryAlbum(id, name)
        }
    }

    private fun saveAlbums(list: List<GalleryAlbum>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name)) }
        preferences.edit().putString("albums", a.toString()).apply()
        albums = list
    }

    private fun updateItem(updated: VaultItem) {
        saveItems(loadItems().map { if (it.id == updated.id) updated else it })
        mediaItems = loadItems()
    }
    private fun moveToTrash(item: VaultItem) {
        updateItem(item.copy(deletedAt = System.currentTimeMillis()))
        notice = "نُقل الملف إلى المحذوفة مؤخراً. يمكنك استعادته خلال 30 يوماً."
    }
    private fun restoreItem(item: VaultItem) {
        updateItem(item.copy(deletedAt = 0L))
        notice = "تمت استعادة الملف."
    }
    private fun deleteForever(item: VaultItem) {
        fileFor(item).delete()
        saveItems(loadItems().filterNot { it.id == item.id })
        mediaItems = loadItems()
    }
    private fun clearTrash() {
        loadItems().filter { it.deletedAt > 0L }.forEach { fileFor(it).delete() }
        saveItems(loadItems().filter { it.deletedAt == 0L })
        mediaItems = loadItems()
        notice = "تم إفراغ المحذوفات نهائياً."
    }
    private fun purgeExpiredTrash() {
        val expired = loadItems().filter { it.deletedAt > 0L && System.currentTimeMillis() - it.deletedAt > 30L * 86400000L }
        if (expired.isNotEmpty()) {
            expired.forEach { fileFor(it).delete() }
            saveItems(loadItems().filterNot { x -> expired.any { it.id == x.id } })
        }
    }
    private fun toggleFavorite(item: VaultItem) = updateItem(item.copy(favorite = !item.favorite))
    private fun addToAlbum(item: VaultItem, id: String) {
        if (id !in item.albumIds) updateItem(item.copy(albumIds = item.albumIds + id))
        notice = "تمت إضافته إلى الألبوم."
    }
    private fun createAlbum(raw: String) {
        val name = raw.trim()
        if (name.isBlank() || albums.any { it.name.equals(name, true) }) return
        saveAlbums(albums + GalleryAlbum(UUID.randomUUID().toString(), name))
        notice = "تم إنشاء الألبوم."
    }
    private fun deleteAlbum(album: GalleryAlbum) {
        saveAlbums(albums.filterNot { it.id == album.id })
        saveItems(loadItems().map { it.copy(albumIds = it.albumIds - album.id) })
        mediaItems = loadItems()
    }
    private fun copyItem(item: VaultItem) {
        lifecycleScope.launch {
            val duplicate = withContext(Dispatchers.IO) {
                runCatching {
                    val original = fileFor(item)
                    val id = UUID.randomUUID().toString()
                    val target = File(File(filesDir, "vault").apply { mkdirs() }, "$id.${original.extension}")
                    original.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
                    val base = item.name.substringBeforeLast('.', item.name)
                    val ext = item.name.substringAfterLast('.', "")
                    item.copy(
                        id = id, name = base + " - نسخة" + if (ext.isBlank()) "" else ".$ext",
                        size = target.length(), addedAt = System.currentTimeMillis(), capturedAt = System.currentTimeMillis(),
                        favorite = false, deletedAt = 0L, albumIds = emptyList()
                    )
                }.getOrNull()
            }
            if (duplicate != null) {
                saveItems(loadItems() + duplicate); mediaItems = loadItems(); notice = "تم إنشاء نسخة داخل المعرض."
            } else notice = "تعذّر نسخ الملف."
        }
    }
    private fun openVideo(item: VaultItem) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", fileFor(item))
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, item.mimeType); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "تشغيل الفيديو"))
        }.onFailure { notice = "ما حصلنا تطبيقاً لتشغيل الفيديو." }
    }
    private fun shareItem(item: VaultItem) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", fileFor(item))
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = item.mimeType; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "مشاركة الملف"))
        }.onFailure { notice = "تعذّرت مشاركة الملف." }
    }
    private fun setWallpaper(item: VaultItem) {
        if (item.isVideo) { notice = "الخلفية متاحة للصور فقط."; return }
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", fileFor(item))
            val intent = Intent(Intent.ACTION_ATTACH_DATA).apply {
                setDataAndType(uri, item.mimeType); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION); putExtra("mimeType", item.mimeType)
            }
            startActivity(Intent.createChooser(intent, "تعيين كخلفية"))
        }.onFailure { notice = "ما قدرنا نفتح أداة تعيين الخلفية." }
    }

    private fun exportItem(item: VaultItem) {
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                var destination: Uri? = null
                try {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        throw IllegalStateException("MediaStore export requires Android 10 or later")
                    }
                    val collection = if (item.isVideo) {
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    } else {
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    }
                    val relativeDirectory = if (item.isVideo) {
                        Environment.DIRECTORY_MOVIES + "/معرضي الخاص"
                    } else {
                        Environment.DIRECTORY_PICTURES + "/معرضي الخاص"
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
                        put(MediaStore.MediaColumns.MIME_TYPE, item.mimeType)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDirectory)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    destination = contentResolver.insert(collection, values)
                        ?: throw IllegalStateException("Unable to create MediaStore item")
                    val source = fileFor(item)
                    val copied = contentResolver.openOutputStream(destination!!, "w")?.use { output ->
                        source.inputStream().use { input -> input.copyTo(output) }
                    } ?: throw IllegalStateException("Unable to open MediaStore destination")
                    if (copied != source.length()) {
                        throw IllegalStateException("Exported file length mismatch")
                    }
                    val ready = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    contentResolver.update(destination!!, ready, null, null)
                    true
                } catch (_: Exception) {
                    destination?.let { runCatching { contentResolver.delete(it, null, null) } }
                    false
                }
            }
            notice = if (saved) {
                "تم حفظ نسخة مطابقة للملف في " +
                    if (item.isVideo) "مجلد الأفلام/معرضي الخاص." else "مجلد الصور/معرضي الخاص."
            } else {
                "تعذّر تصدير الملف. لم نغيّر النسخة المحفوظة داخل التطبيق."
            }
        }
    }

    private fun saveEdits(item: VaultItem, edits: ImageEdits) {
        if (item.isGif || item.isVideo) { notice = "تعديل GIF والفيديو غير متاح حالياً."; return }
        notice = "جارٍ حفظ التعديلات…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val target = fileFor(item)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(target.absolutePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 3500 || bounds.outHeight / sample > 3500) sample *= 2
                    val bmp = BitmapFactory.decodeFile(target.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                        ?: throw IllegalStateException("decode failed")
                    val edited = renderEdits(bmp, edits)
                    val format = when (item.mimeType.lowercase(Locale.ROOT)) {
                        "image/png" -> Bitmap.CompressFormat.PNG
                        "image/webp" -> Bitmap.CompressFormat.WEBP
                        else -> Bitmap.CompressFormat.JPEG
                    }
                    val temp = File(target.parentFile, target.name + ".tmp")
                    FileOutputStream(temp).use { if (!edited.compress(format, 94, it)) throw IllegalStateException("save failed") }
                    if (!temp.renameTo(target)) { temp.copyTo(target, overwrite = true); temp.delete() }
                    val d = dimensions(target)
                    bmp.recycle(); edited.recycle()
                    item.copy(size = target.length(), width = d.first, height = d.second, updatedAt = System.currentTimeMillis())
                }.getOrNull()
            }
            if (result != null) {
                updateItem(result); notice = "تم حفظ تعديلات الصورة."
            } else notice = "تعذّر حفظ التعديلات."
        }
    }

    private fun renderEdits(src: Bitmap, e: ImageEdits): Bitmap {
        val matrix = Matrix().apply {
            postScale(if (e.flipH) -1f else 1f, if (e.flipV) -1f else 1f)
            postRotate(e.rotation)
        }
        val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        val ratio = when (e.crop) { "1:1" -> 1f; "4:3" -> 4f / 3f; "16:9" -> 16f / 9f; else -> rotated.width.toFloat() / rotated.height }
        var w = rotated.width; var h = rotated.height
        if (w.toFloat() / h > ratio) w = (h * ratio).toInt().coerceAtLeast(1) else h = (w / ratio).toInt().coerceAtLeast(1)
        val x = (rotated.width - w) / 2; val y = (rotated.height - h) / 2
        val cropped = if (w != rotated.width || h != rotated.height) Bitmap.createBitmap(rotated, x, y, w, h) else rotated
        val c = e.contrast.coerceIn(0.5f, 1.8f)
        val offset = e.brightness * 255f + e.exposure * 64f + 128f * (1f - c)
        val cm = ColorMatrix().apply {
            setSaturation(e.saturation.coerceIn(0f, 2f))
            postConcat(ColorMatrix(floatArrayOf(c,0f,0f,0f,offset, 0f,c,0f,0f,offset, 0f,0f,c,0f,offset, 0f,0f,0f,1f,0f)))
        }
        val out = Bitmap.createBitmap(cropped.width, cropped.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(cropped, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) })
        if (rotated !== src && rotated !== cropped) rotated.recycle()
        if (cropped !== rotated && cropped !== src) cropped.recycle()
        return out
    }
}


@Suppress("DEPRECATION")
private fun sampleVideoThumbnail(file: File): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ThumbnailUtils.createVideoThumbnail(file, Size(640, 640), null)
    } else {
        ThumbnailUtils.createVideoThumbnail(file.absolutePath, MediaStore.Video.Thumbnails.MINI_KIND)
    }
}.getOrNull()

private fun formatSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024.0)
    else if (mb >= 1) String.format(Locale.US, "%.1f MB", mb)
    else String.format(Locale.US, "%.0f KB", bytes / 1024.0)
}
private fun formatDate(time: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))
private fun sampleBitmap(file: File, maxEdge: Int): Bitmap? {
    if (!file.isFile) return null
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, o)
    var sample = 1
    while (o.outWidth / sample > maxEdge || o.outHeight / sample > maxEdge) sample *= 2
    return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
}

@Composable
private fun PrivateGalleryTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFFB9A2FF), onPrimary = Color(0xFF24164A), secondary = Color(0xFF9DD8D0),
        background = Color(0xFF08090C), surface = Color(0xFF171719), surfaceVariant = Color(0xFF29292C),
        onBackground = Color(0xFFF3F0FA), onSurface = Color(0xFFF3F0FA)
    ), content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GalleryScreen(
    items: List<VaultItem>, albums: List<GalleryAlbum>, notice: String?, onAdd: () -> Unit,
    onTrash: (VaultItem) -> Unit, onRestore: (VaultItem) -> Unit, onDeleteForever: (VaultItem) -> Unit,
    onFavorite: (VaultItem) -> Unit, onOpenVideo: (VaultItem) -> Unit, onShare: (VaultItem) -> Unit,
    onWallpaper: (VaultItem) -> Unit, onCopy: (VaultItem) -> Unit, onSaveEdits: (VaultItem, ImageEdits) -> Unit,
    onExport: (VaultItem) -> Unit,
    onAddToAlbum: (VaultItem, String) -> Unit, onCreateAlbum: (String) -> Unit,
    onDeleteAlbum: (GalleryAlbum) -> Unit, onClearTrash: () -> Unit
) {
    var filter by remember { mutableStateOf("all") }
    var sort by remember { mutableStateOf("capture") }
    var view by remember { mutableStateOf("grid") }
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var trashOpen by remember { mutableStateOf(false) }
    var storageOpen by remember { mutableStateOf(false) }
    var albumManager by remember { mutableStateOf(false) }
    var createAlbum by remember { mutableStateOf(false) }
    var selectedAlbum by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<VaultItem?>(null) }
    var editor by remember { mutableStateOf<VaultItem?>(null) }
    var pendingDeleteItem by remember { mutableStateOf<VaultItem?>(null) }
    var pendingDeletePermanently by remember { mutableStateOf(false) }
    var confirmClearTrash by remember { mutableStateOf(false) }
    var closeStorageAfterClear by remember { mutableStateOf(false) }
    var pendingDeleteAlbum by remember { mutableStateOf<GalleryAlbum?>(null) }

    val active = items.filter { it.deletedAt == 0L }
    val deleted = items.filter { it.deletedAt > 0L }
    val bytes = items.sumOf { it.size }
    val albumTitle = albums.firstOrNull { it.id == selectedAlbum }?.name
    val shown = active.filter { item ->
        val typeMatch = when (filter) {
            "images" -> !item.isVideo
            "videos" -> item.isVideo
            "favorites" -> item.favorite
            "gif" -> item.isGif
            "highres" -> item.isHighResolution
            else -> true
        }
        typeMatch && (selectedAlbum == null || selectedAlbum in item.albumIds) &&
            (query.isBlank() || item.name.contains(query, true) || item.mimeType.contains(query, true))
    }.let { if (sort == "added") it.sortedByDescending { x -> x.addedAt } else it.sortedByDescending { x -> x.capturedAt } }

    Scaffold(
        containerColor = Color(0xFF08090C),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("معرضي الخاص", fontWeight = FontWeight.Bold)
                        Text(albumTitle ?: "صورك وفيديوهاتك في مكان واحد", style = MaterialTheme.typography.labelSmall, color = Color(0xFFA8A5B3))
                    }
                },
                actions = {
                    IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) query = "" }) { Icon(Icons.Default.Search, "بحث") }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Default.MoreVert, "المزيد", tint = Color.White)
                        }
                        DropdownMenu(
                            expanded = menu,
                            onDismissRequest = { menu = false },
                            modifier = Modifier
                                .width(248.dp)
                                .background(Color(0xFF25242B), RoundedCornerShape(22.dp))
                                .border(1.dp, Color(0xFF3B3847), RoundedCornerShape(22.dp)),
                            offset = DpOffset(x = 0.dp, y = 8.dp)
                        ) {
                            Text(
                                "خيارات المعرض",
                                color = Color(0xFFB9A2FF),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 7.dp)
                            )
                            DropdownMenuItem(
                                text = { Text("المحذوفة مؤخراً (" + deleted.size + ")", color = Color.White) },
                                leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = Color(0xFFB9A2FF)) },
                                onClick = { trashOpen = true; menu = false }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (sort == "capture") "الفرز حسب تاريخ الإضافة" else "الفرز حسب تاريخ الالتقاط",
                                        color = Color.White
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.Sort, null, tint = Color(0xFFB9A2FF)) },
                                onClick = { sort = if (sort == "capture") "added" else "capture"; menu = false }
                            )
                            DropdownMenuItem(
                                text = { Text(if (view == "grid") "عرض كقائمة" else "عرض كشبكة", color = Color.White) },
                                leadingIcon = {
                                    Icon(
                                        if (view == "grid") Icons.Default.ViewList else Icons.Default.GridView,
                                        null,
                                        tint = Color(0xFFB9A2FF)
                                    )
                                },
                                onClick = { view = if (view == "grid") "list" else "grid"; menu = false }
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                color = Color(0xFF45424F)
                            )
                            DropdownMenuItem(
                                text = { Text("إدارة الألبومات", color = Color.White) },
                                leadingIcon = { Icon(Icons.Default.Folder, null, tint = Color(0xFFB9A2FF)) },
                                onClick = { albumManager = true; menu = false }
                            )
                            DropdownMenuItem(
                                text = { Text("تفريغ المساحة", color = Color.White) },
                                leadingIcon = { Icon(Icons.Default.Storage, null, tint = Color(0xFFB9A2FF)) },
                                onClick = { storageOpen = true; menu = false }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF08090C), titleContentColor = Color.White)
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onAdd, icon = { Icon(Icons.Default.Add, null) }, text = { Text("إضافة صور وفيديو") },
                containerColor = Color(0xFFB9A2FF), contentColor = Color(0xFF24164A)
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (searchOpen) OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                label = { Text("ابحث عن صورة أو فيديو") }, singleLine = true
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SummaryCard(Modifier.weight(1f), "الملفات", active.size.toString()) { Icon(Icons.Default.ImageIcon, null) }
                SummaryCard(Modifier.weight(1f), "المساحة", formatSize(bytes)) { Icon(Icons.Default.VideoLibrary, null) }
            }
            if (!notice.isNullOrBlank()) Text(notice, color = Color(0xFFBEB2E8), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 18.dp, vertical = 5.dp))
            LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(selected = filter == "all", onClick = { filter = "all" }, label = { Text("الكل") }) }
                item { FilterChip(selected = filter == "images", onClick = { filter = "images" }, label = { Text("الصور") }) }
                item { FilterChip(selected = filter == "videos", onClick = { filter = "videos" }, label = { Text("الفيديو") }) }
                item { FilterChip(selected = filter == "favorites", onClick = { filter = "favorites" }, label = { Text("المفضلة") }) }
                item { FilterChip(selected = filter == "gif", onClick = { filter = "gif" }, label = { Text("GIF") }) }
                item { FilterChip(selected = filter == "highres", onClick = { filter = "highres" }, label = { Text("عالي الدقة") }) }
            }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("الألبومات", color = Color(0xFFA8A5B3), style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = { createAlbum = true }) { Icon(Icons.Default.Add, null, Modifier.size(16.dp)); Text("إنشاء") }
            }
            if (albums.isNotEmpty()) LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(selected = selectedAlbum == null, onClick = { selectedAlbum = null }, label = { Text("الكل") }) }
                items(albums, key = { it.id }) { album ->
                    FilterChip(selected = selectedAlbum == album.id, onClick = {
                        selectedAlbum = if (selectedAlbum == album.id) null else album.id
                    }, label = { Text(album.name) }, leadingIcon = { Icon(Icons.Default.Folder, null, Modifier.size(16.dp)) })
                }
            }
            if (shown.isEmpty()) EmptyGallery(onAdd, if (active.isEmpty()) "المعرض فاضي حالياً" else "ما حصلنا ملفات تطابق اختيارك")
            else if (view == "grid") LazyVerticalGrid(
                columns = GridCells.Fixed(2), modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 112.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(shown, key = { it.id }) { item -> MediaTile(item) {
                    preview = item
                } }
            } else LazyColumn(
                Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(shown, key = { it.id }) { item -> MediaListRow(item) {
                    preview = item
                } }
            }
        }
    }

    preview?.let { item ->
        MediaViewerDialog(item, albums, onClose = { preview = null }, onDelete = {
            pendingDeleteItem = it
            pendingDeletePermanently = false
        }, onFavorite = onFavorite, onShare = onShare, onWallpaper = onWallpaper, onCopy = onCopy,
            onEdit = { editor = it; preview = null }, onAddToAlbum = onAddToAlbum,
            onExport = onExport, onPlayVideo = onOpenVideo)
    }
    editor?.let { item -> ImageEditorDialog(item, onClose = { editor = null }) { onSaveEdits(item, it); editor = null } }
    if (trashOpen) TrashDialog(deleted, { trashOpen = false }, onRestore, {
        pendingDeleteItem = it
        pendingDeletePermanently = true
    }, {
        confirmClearTrash = true
        closeStorageAfterClear = false
    })
    if (storageOpen) StorageDialog(active.size, deleted.size, bytes, { storageOpen = false }) {
        confirmClearTrash = true
        closeStorageAfterClear = true
    }
    pendingDeleteItem?.let { item ->
        val permanent = pendingDeletePermanently
        AlertDialog(
            onDismissRequest = { pendingDeleteItem = null; pendingDeletePermanently = false },
            title = { Text(if (permanent) "حذف نهائي؟" else "نقل إلى المحذوفة مؤخراً؟") },
            text = {
                Text(if (permanent)
                    "هل تريد حذف " + item.name + " نهائياً؟ لن تتمكن من استعادته."
                else
                    "هل تريد نقل " + item.name + " إلى المحذوفة مؤخراً؟ يمكنك استعادته خلال 30 يوماً.")
            },
            confirmButton = {
                TextButton(onClick = {
                    if (permanent) onDeleteForever(item) else {
                        onTrash(item)
                        preview = null
                    }
                    pendingDeleteItem = null
                    pendingDeletePermanently = false
                }) { Text(if (permanent) "حذف نهائي" else "نقل للمحذوفات") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteItem = null; pendingDeletePermanently = false }) {
                    Text("إلغاء")
                }
            }
        )
    }
    if (confirmClearTrash) {
        AlertDialog(
            onDismissRequest = { confirmClearTrash = false; closeStorageAfterClear = false },
            title = { Text("إفراغ المحذوفات نهائياً؟") },
            text = { Text("سيتم حذف " + deleted.size + " ملف نهائياً، ولن تتمكن من استعادتها. هل تريد المتابعة؟") },
            confirmButton = {
                TextButton(onClick = {
                    onClearTrash()
                    confirmClearTrash = false
                    if (closeStorageAfterClear) storageOpen = false
                    closeStorageAfterClear = false
                }) { Text("إفراغ نهائياً") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearTrash = false; closeStorageAfterClear = false }) {
                    Text("إلغاء")
                }
            }
        )
    }
    pendingDeleteAlbum?.let { album ->
        AlertDialog(
            onDismissRequest = { pendingDeleteAlbum = null },
            title = { Text("حذف الألبوم؟") },
            text = {
                Text("سيُحذف الألبوم " + album.name + " فقط. ستبقى الصور والفيديوهات محفوظة في المعرض.")
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteAlbum(album)
                    if (selectedAlbum == album.id) selectedAlbum = null
                    pendingDeleteAlbum = null
                }) { Text("حذف الألبوم") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteAlbum = null }) { Text("إلغاء") }
            }
        )
    }
    if (createAlbum) CreateAlbumDialog({ createAlbum = false }) { onCreateAlbum(it); createAlbum = false }
    if (albumManager) AlbumManagerDialog(albums, active, { albumManager = false }) {
        pendingDeleteAlbum = it
    }
}

@Composable
private fun SummaryCard(modifier: Modifier, title: String, value: String, icon: @Composable () -> Unit) {
    Card(modifier, shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF171719))) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = Color(0xFF2A2540), modifier = Modifier.size(38.dp)) {
                Box(contentAlignment = Alignment.Center) { icon() }
            }
            Spacer(Modifier.width(10.dp))
            Column { Text(title, color = Color(0xFFA8A5B3), style = MaterialTheme.typography.labelMedium); Text(value, color = Color.White, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun EmptyGallery(onAdd: () -> Unit, message: String) {
    Column(Modifier.fillMaxSize().padding(26.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.ImageIcon, null, tint = Color(0xFFB9A2FF), modifier = Modifier.size(60.dp))
        Spacer(Modifier.height(16.dp))
        Text(message, color = Color.White, fontWeight = FontWeight.Bold)
        Text("اختر الصور أو الفيديوهات من الاستوديو لإضافتها.", color = Color(0xFFA8A5B3), modifier = Modifier.padding(top = 6.dp))
        TextButton(onClick = onAdd) { Text("اختيار ملفات") }
    }
}

@Composable
private fun MediaThumbnail(item: VaultItem, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val file = remember(item.id) { File(context.filesDir, "vault").listFiles()?.firstOrNull { it.name.startsWith(item.id + ".") } }
    val image = remember(item.id, item.size, item.updatedAt) { if (item.isVideo || file == null) null else sampleBitmap(file, 640)?.asImageBitmap() }
    Box(modifier.background(Color(0xFF25252A)), contentAlignment = Alignment.Center) {
        if (image != null) Image(image, item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(if (item.isVideo) Icons.Default.PlayCircle else Icons.Default.ImageIcon, null, tint = Color(0xFFB9A2FF), modifier = Modifier.size(48.dp))
        if (item.isVideo || item.isGif) Surface(Modifier.align(Alignment.BottomStart).padding(7.dp), color = Color(0xAA090A0F), shape = RoundedCornerShape(8.dp)) {
            Text(if (item.isVideo) "فيديو" else "GIF", color = Color.White, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun MediaTile(item: VaultItem, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF171719))
    ) {
        MediaThumbnail(item, Modifier.fillMaxWidth().aspectRatio(1.05f))
    }
}

@Composable
private fun MediaListRow(item: VaultItem, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF171719)),
        shape = RoundedCornerShape(14.dp)
    ) {
        MediaThumbnail(item, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
    }
}

@Composable
private fun MediaViewerDialog(
    item: VaultItem, albums: List<GalleryAlbum>, onClose: () -> Unit, onDelete: (VaultItem) -> Unit,
    onFavorite: (VaultItem) -> Unit, onShare: (VaultItem) -> Unit, onWallpaper: (VaultItem) -> Unit,
    onCopy: (VaultItem) -> Unit, onEdit: (VaultItem) -> Unit, onAddToAlbum: (VaultItem, String) -> Unit,
    onExport: (VaultItem) -> Unit, onPlayVideo: (VaultItem) -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    var albumPicker by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val file = remember(item.id) {
        File(context.filesDir, "vault").listFiles()?.firstOrNull { it.name.startsWith(item.id + ".") }
    }
    val bitmap = remember(item.id, item.size, item.updatedAt) {
        file?.let { sampleBitmap(it, 2600)?.asImageBitmap() }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)) {
        Surface(Modifier.fillMaxSize(), color = Color.Black) {
            // The media canvas always occupies the same full-screen layer.
            // Controls are overlays, so hiding them never changes the image bounds or position.
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxSize().clickable { controlsVisible = !controlsVisible },
                    contentAlignment = Alignment.Center
                ) {
                    if (item.isVideo) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.Default.PlayCircle,
                                contentDescription = null,
                                tint = Color(0xFFB9A2FF),
                                modifier = Modifier.size(76.dp)
                            )
                            Spacer(Modifier.height(12.dp))
                            Text("مقطع فيديو محفوظ في معرضك", color = Color.White)
                            TextButton(onClick = { onPlayVideo(item) }) { Text("تشغيل الفيديو") }
                        }
                    } else if (bitmap != null) {
                        Image(
                            bitmap,
                            item.name,
                            Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        Text("تعذّر عرض الصورة.", color = Color.White)
                    }
                }

                if (controlsVisible) {
                    Row(
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .height(56.dp)
                            .background(Color(0xD9101117))
                            .padding(horizontal = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onClose) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = Color.White)
                        }
                        Text(
                            item.name,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                        )
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "خيارات إضافية", tint = Color.White)
                            }
                            DropdownMenu(
                                expanded = menu,
                                onDismissRequest = { menu = false },
                                modifier = Modifier
                                    .width(248.dp)
                                    .background(Color(0xFF25242B), RoundedCornerShape(22.dp))
                                    .border(1.dp, Color(0xFF3B3847), RoundedCornerShape(22.dp)),
                                offset = DpOffset(x = 0.dp, y = 8.dp)
                            ) {
                                Text(
                                    "خيارات الصورة",
                                    color = Color(0xFFB9A2FF),
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 7.dp)
                                )
                                DropdownMenuItem(
                                    text = { Text("التفاصيل") },
                                    leadingIcon = { Icon(Icons.Default.Info, null, tint = Color(0xFFB9A2FF)) },
                                    onClick = { menu = false; details = true }
                                )
                                DropdownMenuItem(
                                    text = { Text("إضافة إلى ألبوم") },
                                    leadingIcon = { Icon(Icons.Default.Folder, null, tint = Color(0xFFB9A2FF)) },
                                    onClick = { menu = false; albumPicker = true }
                                )
                                if (!item.isVideo) {
                                    DropdownMenuItem(
                                        text = { Text("تعيين كخلفية") },
                                        leadingIcon = { Icon(Icons.Default.Wallpaper, null, tint = Color(0xFFB9A2FF)) },
                                        onClick = { menu = false; onWallpaper(item) }
                                    )
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    color = Color(0xFF45424F)
                                )
                                DropdownMenuItem(
                                    text = { Text("نسخ داخل المعرض") },
                                    leadingIcon = { Icon(Icons.Default.ContentCopy, null, tint = Color(0xFFB9A2FF)) },
                                    onClick = { menu = false; onCopy(item) }
                                )
                            }
                        }
                    }

                    Surface(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 46.dp),
                        color = Color(0xF0191A21),
                        shape = RoundedCornerShape(24.dp),
                        tonalElevation = 5.dp
                    ) {
                        Row(
                            Modifier.fillMaxWidth().height(72.dp),
                            horizontalArrangement = Arrangement.SpaceAround,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ViewerAction(Modifier.weight(1f), "مشاركة", Icons.Default.Share, Color.White) {
                                onShare(item)
                            }
                            if (!item.isVideo && !item.isGif) {
                                ViewerAction(Modifier.weight(1f), "تعديل", Icons.Default.Edit, Color.White) {
                                    onEdit(item)
                                }
                            }
                            ViewerAction(
                                Modifier.weight(1f),
                                "المفضلة",
                                if (item.favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                if (item.favorite) Color(0xFFFF7C9D) else Color.White
                            ) { onFavorite(item) }
                            ViewerAction(Modifier.weight(1f), "حفظ للهاتف", Icons.Default.Download, Color.White) {
                                onExport(item)
                            }
                            ViewerAction(Modifier.weight(1f), "حذف", Icons.Default.DeleteOutline, Color.White) {
                                onDelete(item)
                            }
                        }
                    }
                }
            }
        }
    }

    if (details) {
        AlertDialog(
            onDismissRequest = { details = false },
            title = { Text("تفاصيل الملف") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("الاسم: " + item.name)
                    Text("النوع: " + item.mimeType)
                    Text("الحجم: " + formatSize(item.size))
                    if (item.width > 0 && item.height > 0) {
                        Text("الأبعاد: " + item.width + " × " + item.height)
                    }
                    Text("تاريخ الالتقاط: " + formatDate(item.capturedAt))
                    Text("تاريخ الإضافة: " + formatDate(item.addedAt))
                }
            },
            confirmButton = {
                TextButton(onClick = { details = false }) { Text("إغلاق") }
            }
        )
    }

    if (albumPicker) {
        AlertDialog(
            onDismissRequest = { albumPicker = false },
            title = { Text("إضافة إلى ألبوم") },
            text = {
                if (albums.isEmpty()) {
                    Text("أنشئ ألبوماً من الصفحة الرئيسية أولاً.")
                } else {
                    Column {
                        albums.forEach { album ->
                            TextButton(onClick = {
                                onAddToAlbum(item, album.id)
                                albumPicker = false
                            }) {
                                Icon(Icons.Default.Folder, null)
                                Text(album.name)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { albumPicker = false }) { Text("إغلاق") }
            }
        )
    }
}

@Composable
private fun ViewerAction(
    modifier: Modifier,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier.fillMaxHeight().clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(23.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, color = tint, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

@Composable
private fun ImageEditorDialog(item: VaultItem, onClose: () -> Unit, onSave: (ImageEdits) -> Unit) {
    var rotate by remember { mutableStateOf(0f) }
    var ratio by remember { mutableStateOf("الأصلية") }
    var bright by remember { mutableStateOf(0f) }
    var exposure by remember { mutableStateOf(0f) }
    var contrast by remember { mutableStateOf(1f) }
    var saturation by remember { mutableStateOf(1f) }
    var flipH by remember { mutableStateOf(false) }
    var flipV by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf("قص") }

    val context = androidx.compose.ui.platform.LocalContext.current
    val file = remember(item.id) {
        File(context.filesDir, "vault").listFiles()?.firstOrNull { it.name.startsWith(item.id + ".") }
    }
    val preview = remember(item.id, item.size, item.updatedAt) {
        file?.let { sampleBitmap(it, 1800)?.asImageBitmap() }
    }

    fun resetEdits() {
        rotate = 0f
        ratio = "الأصلية"
        bright = 0f
        exposure = 0f
        contrast = 1f
        saturation = 1f
        flipH = false
        flipV = false
    }

    fun saveChanges() {
        val crop = when (ratio) {
            "1:1" -> "1:1"
            "4:3" -> "4:3"
            "16:9" -> "16:9"
            else -> "original"
        }
        onSave(ImageEdits(rotate, crop, bright, exposure, contrast, saturation, flipH, flipV))
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF090A0F)) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().height(60.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق المحرر", tint = Color.White)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("محرر الصور", color = Color.White, fontWeight = FontWeight.Bold)
                        Text(
                            item.name,
                            color = Color(0xFF9C9AA5),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(onClick = ::resetEdits) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("إعادة")
                    }
                    Button(
                        onClick = ::saveChanges,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFB9A2FF),
                            contentColor = Color(0xFF24164A)
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("حفظ", fontWeight = FontWeight.Bold)
                    }
                }

                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xFF11131A)),
                    contentAlignment = Alignment.Center
                ) {
                    if (preview != null) {
                        Image(
                            preview,
                            "معاينة تعديل الصورة",
                            Modifier
                                .fillMaxSize()
                                .padding(10.dp)
                                .graphicsLayer {
                                    rotationZ = rotate
                                    scaleX = if (flipH) -1f else 1f
                                    scaleY = if (flipV) -1f else 1f
                                },
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        Text("تعذّر تحميل الصورة.", color = Color.White)
                    }
                    Surface(
                        Modifier.align(Alignment.TopStart).padding(12.dp),
                        color = Color(0xCC252630),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            "معاينة • " + ratio,
                            color = Color(0xFFE9E3FF),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }

                Surface(
                    Modifier.fillMaxWidth().height(282.dp).navigationBarsPadding(),
                    color = Color(0xFF191A21),
                    shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
                ) {
                    Column(
                        Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            EditorModeChip("قص", tab == "قص") { tab = "قص" }
                            EditorModeChip("تحويل", tab == "تحويل") { tab = "تحويل" }
                            EditorModeChip("ضبط", tab == "ضبط") { tab = "ضبط" }
                        }

                        HorizontalDivider(color = Color(0xFF343641))

                        when (tab) {
                            "قص" -> {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("نسبة القص", color = Color(0xFFECEAF2), fontWeight = FontWeight.SemiBold)
                                    Spacer(Modifier.weight(1f))
                                    Text(ratio, color = Color(0xFFB9A2FF), style = MaterialTheme.typography.labelMedium)
                                }
                                Row(
                                    Modifier.fillMaxWidth().height(58.dp),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    listOf("الأصلية", "1:1", "4:3", "16:9").forEach { value ->
                                        val selected = ratio == value
                                        Surface(
                                            Modifier.weight(1f).fillMaxHeight().clickable { ratio = value },
                                            color = if (selected) Color(0xFF382F50) else Color(0xFF252630),
                                            shape = RoundedCornerShape(16.dp),
                                            border = androidx.compose.foundation.BorderStroke(
                                                if (selected) 1.dp else 0.dp,
                                                if (selected) Color(0xFFB9A2FF) else Color.Transparent
                                            )
                                        ) {
                                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                Text(
                                                    value,
                                                    color = if (selected) Color(0xFFE7DBFF) else Color(0xFFE0DEE8),
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                                )
                                            }
                                        }
                                    }
                                }
                                Text(
                                    "اختر الأبعاد المناسبة للصورة، وسيُطبّق القص عند الحفظ.",
                                    color = Color(0xFF9C9AA5),
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }

                            "تحويل" -> {
                                Row(
                                    Modifier.fillMaxWidth().height(96.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    EditorToolCard(Modifier.weight(1f), "تدوير يسار", Icons.Default.RotateLeft) {
                                        rotate = (rotate + 270f) % 360f
                                    }
                                    EditorToolCard(Modifier.weight(1f), "تدوير يمين", Icons.Default.RotateRight) {
                                        rotate = (rotate + 90f) % 360f
                                    }
                                    EditorToolCard(Modifier.weight(1f), "عكس أفقي", Icons.Default.SwapHoriz) {
                                        flipH = !flipH
                                    }
                                    EditorToolCard(Modifier.weight(1f), "عكس عمودي", Icons.Default.SwapVert) {
                                        flipV = !flipV
                                    }
                                }
                                Text(
                                    "تظهر تغييرات الاتجاه مباشرة في المعاينة.",
                                    color = Color(0xFF9C9AA5),
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }

                            else -> {
                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    EditorSliderRow("السطوع", bright, -0.5f..0.5f) { bright = it }
                                    EditorSliderRow("التعرّض", exposure, -1f..1f) { exposure = it }
                                    EditorSliderRow("التباين", contrast, 0.5f..1.8f) { contrast = it }
                                    EditorSliderRow("التشبّع", saturation, 0f..2f) { saturation = it }
                                }
                                Text(
                                    "حرّك المؤشر للوصول إلى النتيجة المناسبة.",
                                    color = Color(0xFF9C9AA5),
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = Color(0xFF382F50),
            selectedLabelColor = Color(0xFFE7DBFF),
            labelColor = Color(0xFFC8C5D0)
        )
    )
}

@Composable
private fun EditorToolCard(
    modifier: Modifier,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier.fillMaxHeight().clickable(onClick = onClick),
        color = Color(0xFF292A34),
        shape = RoundedCornerShape(17.dp)
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 3.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = label, tint = Color(0xFFECE9F3), modifier = Modifier.size(25.dp))
            Spacer(Modifier.height(7.dp))
            Text(
                label,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EditorSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().height(37.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            color = Color(0xFFE7E4ED),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.width(58.dp)
        )
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.weight(1f).height(34.dp)
        )
        Text(
            String.format(Locale.US, "%.2f", value),
            color = Color(0xFFAAA7B4),
            style = MaterialTheme.typography.labelSmall,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.width(42.dp)
        )
    }
}

@Composable
private fun TrashThumbnail(item: VaultItem) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val file = remember(item.id) {
        File(context.filesDir, "vault").listFiles()?.firstOrNull { it.name.startsWith(item.id + ".") }
    }
    val thumbnail = remember(item.id, item.updatedAt, item.isVideo) {
        file?.let {
            val bitmap = if (item.isVideo) sampleVideoThumbnail(it) else sampleBitmap(it, 640)
            bitmap?.asImageBitmap()
        }
    }

    Box(
        Modifier.size(82.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF292A34)),
        contentAlignment = Alignment.Center
    ) {
        if (thumbnail != null) {
            Image(thumbnail, item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(
                if (item.isVideo) Icons.Default.PlayCircle else Icons.Default.ImageIcon,
                contentDescription = null,
                tint = Color(0xFFB9A2FF),
                modifier = Modifier.size(35.dp)
            )
        }
        Surface(
            Modifier.align(Alignment.BottomStart).padding(4.dp),
            color = Color(0xCC11121A),
            shape = RoundedCornerShape(7.dp)
        ) {
            Text(
                if (item.isVideo) "فيديو" else "صورة",
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
            )
        }
    }
}

@Composable
private fun TrashDialog(
    items: List<VaultItem>, close: () -> Unit, restore: (VaultItem) -> Unit,
    deleteForever: (VaultItem) -> Unit, clear: () -> Unit
) {
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)
    ) {
        Surface(
            Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.84f),
            color = Color(0xFF171820),
            shape = RoundedCornerShape(26.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF343541))
        ) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        Modifier.size(42.dp),
                        color = Color(0xFF30283E),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.DeleteOutline, null, tint = Color(0xFFD4C3FF))
                        }
                    }
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f)) {
                        Text("المحذوفة مؤخراً", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                        Text(items.size.toString() + " ملف", color = Color(0xFFA8A7B3), style = MaterialTheme.typography.labelSmall)
                    }
                    IconButton(onClick = close) {
                        Icon(Icons.Default.Close, "إغلاق", tint = Color(0xFFC9C6D2))
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    "الصور والفيديوهات المحذوفة تظهر هنا، وتُحذف نهائياً بعد 30 يوماً.",
                    color = Color(0xFFA8A7B3),
                    style = MaterialTheme.typography.bodySmall
                )
                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Color(0xFF343541))

                if (items.isEmpty()) {
                    Column(
                        Modifier.weight(1f).fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Default.DeleteSweep, null, tint = Color(0xFFB9A2FF), modifier = Modifier.size(58.dp))
                        Spacer(Modifier.height(12.dp))
                        Text("سلة المحذوفات فارغة", color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text("أي صورة أو فيديو تحذفه سيظهر هنا.", color = Color(0xFFA8A7B3), style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        items(items, key = { it.id }) { item ->
                            Surface(
                                Modifier.fillMaxWidth(),
                                color = Color(0xFF22232C),
                                shape = RoundedCornerShape(18.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF343541))
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TrashThumbnail(item)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            item.name,
                                            color = Color.White,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            formatSize(item.size) + "  •  " + (if (item.isVideo) "فيديو" else "صورة"),
                                            color = Color(0xFFB7B4C2),
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                        Text(
                                            "تاريخ الحذف: " + formatDate(item.deletedAt),
                                            color = Color(0xFF92909D),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        IconButton(
                                            onClick = { restore(item) },
                                            modifier = Modifier.size(40.dp)
                                        ) {
                                            Icon(Icons.Default.Restore, "استعادة", tint = Color(0xFF9DD8D0))
                                        }
                                        IconButton(
                                            onClick = { deleteForever(item) },
                                            modifier = Modifier.size(40.dp)
                                        ) {
                                            Icon(Icons.Default.DeleteForever, "حذف نهائي", tint = Color(0xFFFF9A9A))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(Modifier.padding(top = 8.dp, bottom = 10.dp), color = Color(0xFF343541))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (items.isNotEmpty()) {
                        OutlinedButton(
                            onClick = clear,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF9A9A))
                        ) {
                            Icon(Icons.Default.DeleteSweep, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("إفراغ السلة")
                        }
                    }
                    Button(
                        onClick = close,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFB9A2FF),
                            contentColor = Color(0xFF24164A)
                        )
                    ) {
                        Text("إغلاق")
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageDialog(count: Int, deleted: Int, bytes: Long, close: () -> Unit, clear: () -> Unit) {
    AlertDialog(
        onDismissRequest = close, title = { Text("استخدام مساحة التخزين") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("عدد الملفات المحفوظة: $count")
                Text("حجم الملفات داخل التطبيق: " + formatSize(bytes))
                Text("المحذوفة مؤخراً: $deleted")
                Text("تفريغ سلة المحذوفات يحذف ملفاتها نهائياً ولا يؤثر على النسخ الأصلية في الاستوديو.")
            }
        },
        confirmButton = { if (deleted > 0) TextButton(onClick = clear) { Text("تفريغ المحذوفات") } },
        dismissButton = { TextButton(onClick = close) { Text("إغلاق") } }
    )
}
@Composable
private fun CreateAlbumDialog(close: () -> Unit, create: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close, title = { Text("إنشاء ألبوم") },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("اسم الألبوم") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { create(name) }, enabled = name.isNotBlank()) { Text("إنشاء") } },
        dismissButton = { TextButton(onClick = close) { Text("إلغاء") } }
    )
}
@Composable
private fun AlbumManagerDialog(
    albums: List<GalleryAlbum>, items: List<VaultItem>, close: () -> Unit, delete: (GalleryAlbum) -> Unit
) {
    AlertDialog(
        onDismissRequest = close, title = { Text("إدارة الألبومات") },
        text = {
            if (albums.isEmpty()) Text("ما أنشأت أي ألبوم بعد.")
            else Column {
                albums.forEach { a ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(a.name)
                            Text(items.count { a.id in it.albumIds }.toString() + " ملف", color = Color(0xFFA8A5B3), style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(onClick = { delete(a) }) { Text("حذف الألبوم") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("إغلاق") } }
    )
}
