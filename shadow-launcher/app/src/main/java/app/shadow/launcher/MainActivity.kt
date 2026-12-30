package app.shadow.launcher

import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap

private data class InstalledApp(
    val label: String,
    val packageName: String,
    val icon: Drawable
)

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("shadow_private", MODE_PRIVATE) }
    private val homeLauncherState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        homeLauncherState.value = isDefaultHomeLauncher()
        setContent { ShadowScreen() }
    }

    override fun onResume() {
        super.onResume()
        homeLauncherState.value = isDefaultHomeLauncher()
    }

    private fun isDefaultHomeLauncher(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getSystemService(RoleManager::class.java)
                ?.isRoleHeld(RoleManager.ROLE_HOME) == true
        } else {
            @Suppress("DEPRECATION")
            packageManager.resolveActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY
            )?.activityInfo?.packageName == packageName
        }
    }

    private fun requestDefaultHomeLauncher() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val roleManager = getSystemService(RoleManager::class.java)
                if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    if (!roleManager.isRoleHeld(RoleManager.ROLE_HOME)) {
                        startActivityForResult(
                            roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME),
                            HOME_ROLE_REQUEST
                        )
                    } else {
                        homeLauncherState.value = true
                    }
                    return
                }
            }
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (_: Exception) {
            runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == HOME_ROLE_REQUEST) {
            homeLauncherState.value = isDefaultHomeLauncher()
        }
    }

    private fun loadApps(): List<InstalledApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .mapNotNull { info ->
                val pkg = info.activityInfo.packageName
                if (pkg == packageName) null else runCatching {
                    InstalledApp(
                        info.loadLabel(packageManager).toString(),
                        pkg,
                        info.loadIcon(packageManager)
                    )
                }.getOrNull()
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    @Composable
    private fun ShadowScreen() {
        val allApps = remember { loadApps() }
        var hidden by remember {
            mutableStateOf(
                prefs.getStringSet("hidden_packages", emptySet())?.toSet() ?: emptySet()
            )
        }
        var showHidden by remember { mutableStateOf(false) }
        var search by remember { mutableStateOf("") }
        val isDefaultHome = homeLauncherState.value

        val visibleApps = allApps.filter { app ->
            (app.packageName in hidden) == showHidden &&
                (app.label.contains(search, true) || app.packageName.contains(search, true))
        }

        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = Color(0xFFB9A4FF),
                secondary = Color(0xFF8D78D6),
                background = Color(0xFF0D0B12),
                surface = Color(0xFF191621)
            )
        ) {
            Surface(Modifier.fillMaxSize(), color = Color(0xFF0D0B12)) {
                Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                    Spacer(Modifier.height(28.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "SHADOW",
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Black,
                                color = Color.White
                            )
                            Text(
                                "مساحتك، بطريقتك",
                                color = Color(0xFFAAA3B8),
                                fontSize = 13.sp
                            )
                        }
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = "Private space",
                            tint = Color(0xFFB9A4FF)
                        )
                    }

                    Spacer(Modifier.height(18.dp))
                    HomeLauncherCard(
                        isDefaultHome = isDefaultHome,
                        onSetDefault = { requestDefaultHomeLauncher() }
                    )
                    Spacer(Modifier.height(16.dp))

                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("ابحث عن تطبيق...") },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFF8D78D6),
                            unfocusedBorderColor = Color(0xFF393342),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        )
                    )

                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilterChip(
                            selected = !showHidden,
                            onClick = { showHidden = false },
                            label = { Text("التطبيقات") }
                        )
                        FilterChip(
                            selected = showHidden,
                            onClick = { showHidden = true },
                            label = { Text("المخفية (${hidden.size})") }
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (showHidden) {
                            "اضغط على التطبيق لتشغيله، أو اختر إظهار لإعادته"
                        } else {
                            "اختر إخفاء لنقل التطبيق إلى قائمة SHADOW المخفية"
                        },
                        color = Color(0xFFAAA3B8),
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(8.dp))

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        items(visibleApps, key = { it.packageName }) { app ->
                            AppRow(
                                app = app,
                                hidden = showHidden,
                                onToggle = {
                                    val next = hidden.toMutableSet()
                                    if (app.packageName in next) {
                                        next.remove(app.packageName)
                                    } else {
                                        next.add(app.packageName)
                                    }
                                    hidden = next
                                    prefs.edit().putStringSet("hidden_packages", next).apply()
                                },
                                onLaunch = {
                                    packageManager.getLaunchIntentForPackage(app.packageName)?.let {
                                        runCatching { startActivity(it) }
                                    }
                                }
                            )
                        }
                        if (visibleApps.isEmpty()) {
                            item {
                                Text(
                                    "ما حصلت تطبيقات هنا.",
                                    color = Color(0xFFAAA3B8),
                                    modifier = Modifier.padding(24.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun HomeLauncherCard(
        isDefaultHome: Boolean,
        onSetDefault: () -> Unit
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF211B2C))
        ) {
            Column(Modifier.padding(15.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Home,
                        contentDescription = null,
                        tint = Color(0xFFB9A4FF)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (isDefaultHome) "SHADOW هو واجهة الهاتف الرئيسية"
                        else "فعّل SHADOW كواجهة الهاتف الرئيسية",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (isDefaultHome) {
                        "الآن تظهر قائمة SHADOW بدل درج تطبيقات شاومي. التطبيقات المخفية تبقى داخل تبويب المخفية."
                    } else {
                        "هذه الخطوة ضرورية: من دونها ستبقى أيقونات الألعاب ظاهرة في واجهة شاومي حتى لو أخفيتها هنا."
                    },
                    color = Color(0xFFB8B1C5),
                    fontSize = 12.sp
                )
                if (!isDefaultHome) {
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onSetDefault,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("تعيين SHADOW كواجهة رئيسية")
                    }
                }
            }
        }
    }

    @Composable
    private fun AppRow(
        app: InstalledApp,
        hidden: Boolean,
        onToggle: () -> Unit,
        onLaunch: () -> Unit
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF191621))
                .clickable { onLaunch() }
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val bitmap = remember(app.packageName) {
                app.icon.toBitmap(96, 96).asImageBitmap()
            }
            Image(
                bitmap,
                contentDescription = app.label,
                modifier = Modifier.size(42.dp).clip(CircleShape)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(app.label, color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(
                    app.packageName,
                    color = Color(0xFF898294),
                    fontSize = 10.sp
                )
            }
            TextButton(onClick = onToggle) {
                Text(if (hidden) "إظهار" else "إخفاء")
            }
        }
    }

    companion object {
        private const val HOME_ROLE_REQUEST = 410
    }
}
