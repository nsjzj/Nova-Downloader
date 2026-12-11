package com.nsjzj.privategallery

import android.content.ContentResolver
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Image as ImageIcon
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class VaultItem(
    val id: String,
    val name: String,
    val mimeType: String,
    val size: Long,
    val addedAt: Long
) {
    val isVideo: Boolean get() = mimeType.startsWith("video/")
}

class MainActivity : ComponentActivity() {
    private val preferences by lazy { getSharedPreferences("private_gallery", MODE_PRIVATE) }
    private var mediaItems by mutableStateOf<List<VaultItem>>(emptyList())
    private var importNotice by mutableStateOf<String?>(null)
    private lateinit var mediaPicker: androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mediaItems = loadItems()
        mediaPicker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { selected ->
            if (selected.isNotEmpty()) importSelected(selected)
        }
        setContent {
            PrivateGalleryTheme {
                GalleryScreen(
                    items = mediaItems,
                    notice = importNotice,
                    onAdd = {
                        mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    },
                    onDelete = ::deleteItem,
                    onOpenVideo = ::openVideo
                )
            }
        }
    }

    private fun importSelected(uris: List<Uri>) {
        importNotice = "جارٍ نسخ الملفات إلى المساحة الخاصة…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { copyIntoVault(uris) }
            mediaItems = loadItems()
            importNotice = when {
                result.first > 0 && result.second == 0 ->
                    "تم حفظ " + result.first + " ملف. تأكد من ظهوره هنا قبل حذف الأصل من الاستوديو."
                result.first > 0 ->
                    "تم حفظ " + result.first + " ملف، وتعذّر نسخ " + result.second + "."
                else -> "ما قدرنا نحفظ الملفات المحددة. حاول مرة ثانية."
            }
        }
    }

    private fun copyIntoVault(uris: List<Uri>): Pair<Int, Int> {
        val directory = File(filesDir, "vault").apply { mkdirs() }
        var copied = 0
        var failed = 0
        val current = loadItems()
        uris.forEach { uri ->
            var destination: File? = null
            try {
                val mime = contentResolver.getType(uri) ?: "application/octet-stream"
                if (!mime.startsWith("image/") && !mime.startsWith("video/")) {
                    failed++
                    return@forEach
                }
                val originalName = queryDisplayName(contentResolver, uri)
                val extension = originalName.substringAfterLast('.', "").takeIf { it.length in 1..8 }
                    ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                    ?: if (mime.startsWith("video/")) "mp4" else "jpg"
                val id = UUID.randomUUID().toString()
                val target = File(directory, id + "." + extension)
                destination = target
                val input = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Unable to open selected media")
                input.use { source ->
                    FileOutputStream(target).use { output -> source.copyTo(output) }
                }
                if (target.length() == 0L) {
                    target.delete()
                    failed++
                    return@forEach
                }
                current.add(
                    VaultItem(
                        id = id,
                        name = originalName.ifBlank { "ملف " + (copied + 1) },
                        mimeType = mime,
                        size = target.length(),
                        addedAt = System.currentTimeMillis()
                    )
                )
                copied++
            } catch (_: Exception) {
                destination?.delete()
                failed++
            }
        }
        saveItems(current)
        return copied to failed
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) return cursor.getString(index) ?: "ملف"
            }
        }
        return "ملف"
    }

    private fun loadItems(): MutableList<VaultItem> {
        val json = preferences.getString("items", "[]") ?: "[]"
        val parsed = runCatching { JSONArray(json) }.getOrNull() ?: JSONArray()
        val result = mutableListOf<VaultItem>()
        for (index in 0 until parsed.length()) {
            val entry = parsed.optJSONObject(index) ?: continue
            val item = VaultItem(
                id = entry.optString("id"),
                name = entry.optString("name", "ملف"),
                mimeType = entry.optString("mimeType"),
                size = entry.optLong("size"),
                addedAt = entry.optLong("addedAt")
            )
            if (item.id.isNotBlank() && fileFor(item).isFile) result.add(item)
        }
        return result.sortedByDescending { it.addedAt }.toMutableList()
    }

    private fun saveItems(items: List<VaultItem>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("mimeType", item.mimeType)
                    .put("size", item.size)
                    .put("addedAt", item.addedAt)
            )
        }
        preferences.edit().putString("items", array.toString()).apply()
    }

    private fun fileFor(item: VaultItem): File {
        val directory = File(filesDir, "vault")
        return directory.listFiles()?.firstOrNull { it.name.startsWith(item.id + ".") }
            ?: File(directory, item.id)
    }

    private fun deleteItem(item: VaultItem) {
        fileFor(item).delete()
        mediaItems = loadItems()
        saveItems(mediaItems)
        importNotice = "تم حذف الملف من المساحة الخاصة فقط."
    }

    private fun openVideo(item: VaultItem) {
        val file = fileFor(item)
        if (!file.isFile) {
            importNotice = "الملف غير موجود."
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, item.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "تشغيل الفيديو"))
        }.onFailure {
            importNotice = "ما حصلنا تطبيقاً لتشغيل هذا الفيديو."
        }
    }
}

private fun formatSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024) String.format("%.1f GB", mb / 1024.0)
    else if (mb >= 1) String.format("%.1f MB", mb)
    else String.format("%.0f KB", bytes / 1024.0)
}

@Composable
private fun PrivateGalleryTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFFB9A2FF),
            onPrimary = Color(0xFF24164A),
            secondary = Color(0xFF9DD8D0),
            background = Color(0xFF0B0D12),
            surface = Color(0xFF151923),
            surfaceVariant = Color(0xFF222837),
            onBackground = Color(0xFFF3F0FA),
            onSurface = Color(0xFFF3F0FA)
        ),
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GalleryScreen(
    items: List<VaultItem>,
    notice: String?,
    onAdd: () -> Unit,
    onDelete: (VaultItem) -> Unit,
    onOpenVideo: (VaultItem) -> Unit
) {
    var filter by remember { mutableStateOf("all") }
    var selectedForDelete by remember { mutableStateOf<VaultItem?>(null) }
    var preview by remember { mutableStateOf<VaultItem?>(null) }
    val visibleItems = items.filter {
        when (filter) {
            "images" -> !it.isVideo
            "videos" -> it.isVideo
            else -> true
        }
    }
    val totalSize = items.sumOf { it.size }

    Scaffold(
        containerColor = Color(0xFF0B0D12),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("معرضي الخاص", fontWeight = FontWeight.Bold)
                        Text("ملفاتك محفوظة داخل التطبيق", style = MaterialTheme.typography.labelSmall, color = Color(0xFFA8A5B3))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF0B0D12),
                    titleContentColor = Color(0xFFF3F0FA)
                )
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onAdd,
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("إضافة صور وفيديو") },
                containerColor = Color(0xFFB9A2FF),
                contentColor = Color(0xFF24164A)
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SummaryCard(Modifier.weight(1f), "الملفات", items.size.toString()) {
                    Icon(Icons.Default.ImageIcon, contentDescription = null)
                }
                SummaryCard(Modifier.weight(1f), "المساحة", formatSize(totalSize)) {
                    Icon(Icons.Default.VideoLibrary, contentDescription = null)
                }
            }
            if (!notice.isNullOrBlank()) {
                Text(
                    notice,
                    color = Color(0xFFBEB2E8),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(selected = filter == "all", onClick = { filter = "all" }, label = { Text("الكل") })
                FilterChip(selected = filter == "images", onClick = { filter = "images" }, label = { Text("الصور") })
                FilterChip(selected = filter == "videos", onClick = { filter = "videos" }, label = { Text("الفيديو") })
            }
            if (visibleItems.isEmpty()) {
                EmptyGallery(onAdd)
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 112.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(visibleItems, key = { it.id }) { item ->
                        MediaTile(
                            item = item,
                            onClick = { if (item.isVideo) onOpenVideo(item) else preview = item },
                            onDelete = { selectedForDelete = item }
                        )
                    }
                }
            }
        }
    }

    selectedForDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { selectedForDelete = null },
            title = { Text("حذف من المعرض الخاص؟") },
            text = { Text("سيتم حذف النسخة الموجودة داخل التطبيق فقط، ولن يتأثر الملف الأصلي في الاستوديو.") },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(item)
                    selectedForDelete = null
                }) { Text("حذف") }
            },
            dismissButton = { TextButton(onClick = { selectedForDelete = null }) { Text("إلغاء") } }
        )
    }

    preview?.let { item ->
        val file = FileForUi(item)
        val bitmap = remember(item.id) {
            runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
        }
        AlertDialog(
            onDismissRequest = { preview = null },
            confirmButton = { TextButton(onClick = { preview = null }) { Text("إغلاق") } },
            title = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                if (bitmap != null) {
                    Image(bitmap, contentDescription = item.name, modifier = Modifier.fillMaxWidth(), contentScale = ContentScale.Fit)
                } else Text("تعذّر عرض الصورة.")
            },
            containerColor = Color(0xFF171B25)
        )
    }
}

@Composable
private fun SummaryCard(
    modifier: Modifier,
    title: String,
    value: String,
    icon: @Composable () -> Unit
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF171B25))
    ) {
        Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = Color(0xFF2A2540), modifier = Modifier.size(38.dp)) {
                Box(contentAlignment = Alignment.Center) { icon() }
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text(title, color = Color(0xFFA8A5B3), style = MaterialTheme.typography.labelMedium)
                Text(value, color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun EmptyGallery(onAdd: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(shape = CircleShape, color = Color(0xFF211D31), modifier = Modifier.size(82.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Default.ImageIcon, contentDescription = null, tint = Color(0xFFB9A2FF), modifier = Modifier.size(38.dp))
            }
        }
        Spacer(Modifier.height(18.dp))
        Text("المعرض فاضي حالياً", color = Color.White, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "اضغط على زر الإضافة واختر الصور أو الفيديوهات من الاستوديو.",
            color = Color(0xFFA8A5B3),
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(16.dp))
        TextButton(onClick = onAdd) { Text("اختيار ملفات") }
    }
}

@Composable
private fun MediaTile(
    item: VaultItem,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val file = FileForUi(item)
    val bitmap = remember(item.id) {
        if (item.isVideo) null else runCatching {
            BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
        }.getOrNull()
    }
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF171B25))
    ) {
        Column {
            Box(
                modifier = Modifier.fillMaxWidth().aspectRatio(1.05f).background(Color(0xFF252B38)),
                contentAlignment = Alignment.Center
            ) {
                if (bitmap != null) {
                    Image(bitmap, contentDescription = item.name, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(
                        if (item.isVideo) Icons.Default.PlayCircle else Icons.Default.ImageIcon,
                        contentDescription = null,
                        tint = Color(0xFFB9A2FF),
                        modifier = Modifier.size(54.dp)
                    )
                }
                if (item.isVideo) {
                    Surface(
                        modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
                        color = Color(0xAA090A0F),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("فيديو", color = Color.White, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
                    }
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).size(34.dp).clip(CircleShape).background(Color(0xAA090A0F))
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "حذف", tint = Color.White)
                }
            }
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
                Text(item.name, color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(formatSize(item.size), color = Color(0xFFA8A5B3), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun FileForUi(item: VaultItem): File {
    val context = androidx.compose.ui.platform.LocalContext.current
    val directory = File(context.filesDir, "vault")
    return remember(item.id) {
        directory.listFiles()?.firstOrNull { it.name.startsWith(item.id + ".") } ?: File(directory, item.id)
    }
}
