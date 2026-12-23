package hk.homeguardian

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.app.usage.UsageStatsManager
import android.app.usage.UsageEvents
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar

class UsageTrackerService : Service() {
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var isRunning = false

    private var lastTopApp: String? = null
    private var lastTickTime = System.currentTimeMillis()
    private val iconBase64Cache = mutableMapOf<String, String>()
    private var loopCounter = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (isRunning) return START_STICKY
        isRunning = true

        createNotificationChannel()
        val notification = NotificationCompat.Builder(this, "usage_channel")
            .setContentTitle("HomeGuardian")
            .setContentText("正在背景監控使用時間與 App 限制...")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .build()

        try {
            startForeground(1, notification)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        serviceScope.launch {
            while (isActive) {
                try {
                    checkLockStatusAndLockApp()

                    loopCounter++
                    if (loopCounter >= 10) {
                        fetchAndUploadUsageStats()
                        loopCounter = 0
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                delay(3000)
            }
        }
        return START_STICKY
    }

    private fun checkLockStatusAndLockApp() {
        val url = URL("http://10.0.2.2:3000/get_lock_status")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 2000
            conn.readTimeout = 2000

            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                val response = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(response)
                val lockedArray = json.optJSONArray("lockedApps")
                val lockedList = mutableListOf<String>()

                if (lockedArray != null) {
                    for (i in 0 until lockedArray.length()) {
                        lockedList.add(lockedArray.getString(i))
                    }
                }
                if (lockedList.isNotEmpty()) {
                    val currentTopApp = getForegroundAppPackage()
                    if (currentTopApp != null
                        && lockedList.contains(currentTopApp)
                        && currentTopApp != packageName) {
                        val lockIntent = Intent(this, LockScreenActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            putExtra("LOCKED_PACKAGE", currentTopApp)
                        }
                        startActivity(lockIntent)
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchAndUploadUsageStats() {
        val usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val pm = packageManager

        val currentTopApp = getForegroundAppPackage() ?: "Unknown"
        val now = System.currentTimeMillis()
        val diffSeconds = (now - lastTickTime) / 1000

        val calendar = Calendar.getInstance()
        val endTime = calendar.timeInMillis
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        val startTime = calendar.timeInMillis

        val aggregateStats = usageStatsManager.queryAndAggregateUsageStats(startTime, endTime)
        val dataList = mutableListOf<AppUsageInfo>()

        aggregateStats.values.filter { it.totalTimeInForeground > 0 }.forEach { stats ->
            val pkgName = stats.packageName
            var appName = pkgName
            var iconBase64 = ""
            try {
                val appInfo = pm.getApplicationInfo(pkgName, 0)
                appName = pm.getApplicationLabel(appInfo).toString()
                iconBase64 = iconBase64Cache.getOrPut(pkgName) {
                    getIconAsBase64(pkgName)
                }
            } catch (e: PackageManager.NameNotFoundException) {}

            var totalSeconds = stats.totalTimeInForeground / 1000

            if (pkgName == currentTopApp && currentTopApp == lastTopApp && currentTopApp != "Unknown") {
                totalSeconds += diffSeconds
            }

            dataList.add(AppUsageInfo(pkgName, appName, totalSeconds, null, iconBase64))
        }

        if (dataList.none { it.packageName == currentTopApp } && currentTopApp != "Unknown") {
            dataList.add(AppUsageInfo(currentTopApp, currentTopApp, diffSeconds, null, null))
        }

        lastTopApp = currentTopApp
        lastTickTime = now

        val sortedList = dataList.sortedByDescending { it.totalSeconds }
        sendDataToServer(sortedList, currentTopApp)
    }

    /**
     * ✅【步驟 1 修正】前台 App 判斷：
     *  1. 先查最近 5 分鐘的 ACTIVITY_RESUMED 事件（快速、準確）
     *  2. 事件窗內沒資料（代表使用者已經 N 分鐘沒切 App）→ 用 queryUsageStats 抓 lastTimeUsed 最大者
     */
    private fun getForegroundAppPackage(): String? {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()

        // 方案 A：最近 5 分鐘事件
        val events = usm.queryEvents(now - 300_000, now)
        val event = UsageEvents.Event()
        var lastResumedPkg: String? = null
        var lastResumedTime = 0L
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
                && event.timeStamp > lastResumedTime) {
                lastResumedPkg = event.packageName
                lastResumedTime = event.timeStamp
            }
        }
        if (lastResumedPkg != null) return lastResumedPkg

        // 方案 B：兜底（App 已經開了很久沒切）
        val stats = usm.queryUsageStats(
            UsageStatsManager.INTERVAL_DAILY,
            now - 86_400_000L,
            now
        ) ?: return null
        return stats.maxByOrNull { it.lastTimeUsed }?.packageName
    }

    private fun sendDataToServer(dataList: List<AppUsageInfo>, currentTopApp: String) {
        val url = URL("http://10.0.2.2:3000/data")
        val conn = url.openConnection() as HttpURLConnection

        try {
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.doOutput = true
            conn.connectTimeout = 5000
            conn.readTimeout = 5000

            // ✅【步驟 7 修正】改用 JSONObject/JSONArray，避免 appName 內有 " 導致 JSON 爆掉
            val array = JSONArray()
            dataList.forEach { app ->
                val obj = JSONObject().apply {
                    put("packageName", app.packageName)
                    put("appName", app.appName)
                    put("totalSeconds", app.totalSeconds)
                    put("iconBase64", app.iconBase64 ?: "")
                }
                array.put(obj)
            }

            val body = JSONObject().apply {
                put("currentActiveApp", currentTopApp)
                put("rawData", array)
            }.toString()

            OutputStreamWriter(conn.outputStream, "UTF-8").use { writer ->
                writer.write(body)
                writer.flush()
            }

            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                println("背景服務：數據上傳成功！當前前台 App: $currentTopApp")
            }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            conn.disconnect()
        }
    }

    private fun getIconAsBase64(pkgName: String): String {
        return try {
            val drawable = packageManager.getApplicationIcon(pkgName)
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)

            val outputStream = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 80, outputStream)

            "data:image/jpeg;base64," + Base64.encodeToString(
                outputStream.toByteArray(), Base64.NO_WRAP
            )
        } catch (e: Exception) {
            e.printStackTrace()
            ""
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "usage_channel",
                "使用時間監控",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}