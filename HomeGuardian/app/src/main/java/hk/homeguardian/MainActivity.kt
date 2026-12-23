package hk.homeguardian

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import hk.homeguardian.ui.theme.HomeGuardianTheme
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import android.net.Uri
import androidx.compose.material3.Button
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height


// ✅ 修改資料類別：保留 icon (給UI)，新增 iconBase64 (給伺服器)
data class AppUsageInfo(
    val packageName: String,
    val appName: String,
    val totalSeconds: Long,
    val icon: Drawable? = null,
    val iconBase64: String? = null
)

class MainActivity : ComponentActivity() {

    private var hasPermission by mutableStateOf(false)
    private var appUsageList by mutableStateOf<List<AppUsageInfo>>(emptyList())
    private var serverMessage by mutableStateOf("等待伺服器連線...")
    private var lastUpdateTime = System.currentTimeMillis()
    private val iconCache = mutableMapOf<String, Drawable?>()

    private val requestNotificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) startTrackerService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // ✅【步驟 3 新增】引導使用者開「懸浮視窗」權限
        //    沒有這個權限，Android 10+ 從背景 startActivity(鎖屏) 會被系統擋掉
        if (!Settings.canDrawOverlays(this)) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            HomeGuardianTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    Column(modifier = Modifier.padding(innerPadding)) {

                        // ✅ 順帶在 UI 上顯示懸浮窗狀態，讓家長知道要不要去開
                        val hasOverlay = remember {
                            mutableStateOf(Settings.canDrawOverlays(this@MainActivity))
                        }
                        if (!hasOverlay.value) {
                            Text(
                                text = "⚠️ 尚未開啟『顯示在其他 App 上層』權限，鎖屏可能無法跳出。",
                                color = androidx.compose.ui.graphics.Color.Red,
                                modifier = Modifier.padding(16.dp)
                            )
                            Button(
                                onClick = {
                                    startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:$packageName")
                                        )
                                    )
                                },
                                modifier = Modifier.padding(horizontal = 16.dp)
                            ) {
                                Text("前往開啟懸浮窗權限")
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        Text(
                            text = "伺服器狀態: $serverMessage",
                            modifier = Modifier.padding(16.dp)
                        )

                        UsageScreen(
                            hasPermission = hasPermission,
                            usageList = appUsageList,
                            onRequestPermission = {
                                try {
                                    val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                    }
                                    this@MainActivity.startActivity(intent)
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            // ... LaunchedEffect(Unit) 原本那段完全不動
        }
    }

    override fun onResume() {
        super.onResume()
        hasPermission = checkUsageStatsPermission()
        if (hasPermission) {
            loadUsageStatsForUI()
            startTrackerService()
        }
    }

    private fun startTrackerService() {
        val intent = Intent(this, UsageTrackerService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun checkUsageStatsPermission(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        return appOps.noteOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
    }

    private fun loadUsageStatsForUI() {
        CoroutineScope(Dispatchers.IO).launch {
            val usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val pm = packageManager
            val calendar = Calendar.getInstance()
            val endTime = calendar.timeInMillis
            calendar.set(Calendar.HOUR_OF_DAY, 0)
            calendar.set(Calendar.MINUTE, 0)
            calendar.set(Calendar.SECOND, 0)
            val startTime = calendar.timeInMillis

            val aggregateStats = usageStatsManager.queryAndAggregateUsageStats(startTime, endTime)
            val newList = mutableListOf<AppUsageInfo>()

            aggregateStats.values.filter { it.totalTimeInForeground > 0 }.forEach { stats ->
                val pkgName = stats.packageName
                var appName = pkgName
                var icon: Drawable? = null

                if (iconCache.containsKey(pkgName)) {
                    icon = iconCache[pkgName]
                    try {
                        val appInfo = pm.getApplicationInfo(pkgName, 0)
                        appName = pm.getApplicationLabel(appInfo).toString()
                    } catch (e: PackageManager.NameNotFoundException) {}
                } else {
                    try {
                        val appInfo = pm.getApplicationInfo(pkgName, 0)
                        appName = pm.getApplicationLabel(appInfo).toString()
                        icon = pm.getApplicationIcon(appInfo)
                        iconCache[pkgName] = icon
                    } catch (e: PackageManager.NameNotFoundException) {}
                }

                var totalSeconds = stats.totalTimeInForeground / 1000
                if (pkgName == packageName) {
                    totalSeconds += (System.currentTimeMillis() - lastUpdateTime) / 1000
                    lastUpdateTime = System.currentTimeMillis()
                }

                // UI 只需要 Drawable，不用 Base64
                newList.add(AppUsageInfo(pkgName, appName, totalSeconds, icon, null))
            }

            if (newList.none { it.packageName == packageName }) {
                newList.add(AppUsageInfo(packageName, "HomeGuardian", (System.currentTimeMillis() - lastUpdateTime) / 1000, null, null))
            }

            withContext(Dispatchers.Main) {
                appUsageList = newList.sortedByDescending { it.totalSeconds }
            }
        }
    }
}

@Composable
fun UsageScreen(
    hasPermission: Boolean,
    usageList: List<AppUsageInfo>,
    onRequestPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.padding(16.dp)) {
        if (!hasPermission) {
            Text(text = "HomeGuardian 需要「使用量資料存取權」來統計螢幕時間。")
            Button(onClick = onRequestPermission, modifier = Modifier.padding(top = 8.dp)) {
                Text("前往設定開啟權限")
            }
        } else {
            Text(text = "今日 App 使用時間排名（數據已自動上傳）：", modifier = Modifier.padding(bottom = 8.dp))
            LazyColumn {
                items(usageList) { appInfo ->
                    Row(
                        modifier = Modifier.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (appInfo.icon != null) {
                            Image(
                                painter = rememberDrawablePainter(drawable = appInfo.icon),
                                contentDescription = appInfo.appName,
                                modifier = Modifier.size(40.dp).padding(end = 12.dp)
                            )
                        }
                        Column {
                            Text(text = appInfo.appName)
                            val mins = appInfo.totalSeconds / 60
                            val secs = appInfo.totalSeconds % 60
                            Text(text = "${mins} 分鐘 ${secs} 秒")
                        }
                    }
                }
            }
        }
    }
}