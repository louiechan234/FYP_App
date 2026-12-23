package hk.homeguardian.homeguardianparent

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    // Node.js 伺服器設定
    private var nodeUrl by mutableStateOf("")
    // Spring Boot 伺服器設定 (預設 8080)
    private var springUrl by mutableStateOf("")
    private var childId by mutableStateOf("child_01")

    private var apps by mutableStateOf<List<ParentAppData>>(emptyList())
    private var activeApp by mutableStateOf("Unknown")
    private var errorMsg by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("parent_prefs", Context.MODE_PRIVATE)
        nodeUrl = prefs.getString("node_url", "http://10.0.2.2:3000") ?: ""
        springUrl = prefs.getString("spring_url", "http://10.0.2.2:8080") ?: ""
        childId = prefs.getString("child_id", "child_01") ?: ""

        setContent {
            MaterialTheme {
                MainAppScreen(
                    nodeUrl = nodeUrl,
                    springUrl = springUrl,
                    childId = childId,
                    apps = apps,
                    activeApp = activeApp,
                    errorMsg = errorMsg,
                    onSaveSettings = { nUrl, sUrl, cId ->
                        nodeUrl = nUrl.trim().trimEnd('/')
                        springUrl = sUrl.trim().trimEnd('/')
                        childId = cId.trim()
                        prefs.edit().apply {
                            putString("node_url", nodeUrl)
                            putString("spring_url", springUrl)
                            putString("child_id", childId)
                        }.apply()
                    },
                    onLock = { pkg -> runCmd { ApiClient.lock(nodeUrl, pkg) } },
                    onUnlock = { pkg -> runCmd { ApiClient.unlock(nodeUrl, pkg) } }
                )
            }

            // 只有切換到「App 控制」時才輪詢 Node.js
            LaunchedEffect(nodeUrl) {
                if (nodeUrl.isEmpty()) return@LaunchedEffect
                while (true) {
                    refreshApps()
                    delay(3000)
                }
            }
        }
    }

    private suspend fun refreshApps() {
        if (nodeUrl.isEmpty()) return
        try {
            apps = ApiClient.getAllApps(nodeUrl)
            activeApp = ApiClient.getKidStatus(nodeUrl)
            errorMsg = ""
        } catch (e: Exception) {
            errorMsg = "連線失敗: ${e.message}"
        }
    }

    private fun runCmd(block: suspend () -> Unit) {
        if (nodeUrl.isEmpty()) return
        lifecycleScope.launch {
            try {
                block()
                refreshApps()
            } catch (e: Exception) {
                errorMsg = "操作失敗: ${e.message}"
            }
        }
    }
}

@Composable
fun MainAppScreen(
    nodeUrl: String,
    springUrl: String,
    childId: String,
    apps: List<ParentAppData>,
    activeApp: String,
    errorMsg: String,
    onSaveSettings: (String, String, String) -> Unit,
    onLock: (String) -> Unit,
    onUnlock: (String) -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    icon = { Icon(Icons.Default.PhoneAndroid, contentDescription = "Apps") },
                    label = { Text("應用控制") },
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 }
                )
                NavigationBarItem(
                    icon = { Icon(Icons.Default.Book, contentDescription = "Classroom") },
                    label = { Text("功課監控") },
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 }
                )
            }
        }
    ) { paddingValues ->
        Box(modifier = Modifier.padding(paddingValues).fillMaxSize()) {
            if (selectedTab == 0) {
                // 第一頁：App 使用量控制 (保留原本的 UI)
                AppsControlScreen(
                    serverUrl = nodeUrl,
                    apps = apps,
                    activeApp = activeApp,
                    errorMsg = errorMsg,
                    onOpenSettings = { showSettings = true },
                    onLock = onLock,
                    onUnlock = onUnlock
                )
            } else {
                // 第二頁：Google Classroom 監控
                ClassroomScreen(
                    springUrl = springUrl,
                    childId = childId,
                    onOpenSettings = { showSettings = true }
                )
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            initialNodeUrl = nodeUrl,
            initialSpringUrl = springUrl,
            initialChildId = childId,
            onDismiss = { showSettings = false },
            onSave = { n, s, c ->
                onSaveSettings(n, s, c)
                showSettings = false
            }
        )
    }
}

// ================= 🏫 Google Classroom UI =================
@Composable
fun ClassroomScreen(springUrl: String, childId: String, onOpenSettings: () -> Unit) {
    var courses by remember { mutableStateOf<List<ClassroomCourse>>(emptyList()) }
    var selectedCourse by remember { mutableStateOf<ClassroomCourse?>(null) }
    var assignments by remember { mutableStateOf<List<ClassroomAssignment>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }

    // 載入課程列表
    LaunchedEffect(springUrl, childId) {
        if (springUrl.isNotEmpty()) {
            isLoading = true
            courses = ApiClient.getCourses(springUrl, childId)
            if (courses.isNotEmpty() && selectedCourse == null) {
                selectedCourse = courses.first()
            }
            isLoading = false
        }
    }

    // 載入作業列表
    LaunchedEffect(selectedCourse) {
        if (selectedCourse != null && springUrl.isNotEmpty()) {
            isLoading = true
            assignments = ApiClient.getAssignments(springUrl, childId, selectedCourse!!.id)
            isLoading = false
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("📚 功課監控 (${childId})", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(springUrl, fontSize = 11.sp, color = Color.Gray)
            }
            TextButton(onClick = onOpenSettings) { Text("⚙️ 設定") }
        }

        Spacer(Modifier.height(16.dp))

        if (isLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Column
        }

        if (courses.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("沒有找到課程，請確認 Spring Boot 是否運行且已綁定 Google 帳號。", color = Color.Gray)
            }
            return@Column
        }

        // 課程下拉選單 (模擬 HTML 的 select)
        var expanded by remember { mutableStateOf(false) }
        Box {
            Button(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(selectedCourse?.name ?: "選擇課程", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                courses.forEach { course ->
                    DropdownMenuItem(
                        text = { Text(course.name) },
                        onClick = {
                            selectedCourse = course
                            expanded = false
                        }
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // 作業列表
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(assignments) { item ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (item.isDone) Color(0xFFD1FAE5) else Color(0xFFFEE2E2) // 淺綠 / 淺紅
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.title, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text(
                                if (item.isDone) "✅ 已繳交" else "⏳ 未繳交",
                                color = if (item.isDone) Color(0xFF047857) else Color(0xFFB91C1C),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

// ================= 📱 原有：App 控制 UI =================
@Composable
fun AppsControlScreen(
    serverUrl: String,
    apps: List<ParentAppData>,
    activeApp: String,
    errorMsg: String,
    onOpenSettings: () -> Unit,
    onLock: (String) -> Unit,
    onUnlock: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("🛡️ 應用控制", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(serverUrl, fontSize = 12.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onOpenSettings) { Text("⚙️ 設定") }
        }

        Spacer(Modifier.height(12.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        ) {
            Row(modifier = Modifier.padding(16.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (activeApp != "Unknown" && serverUrl.isNotEmpty()) {
                    AsyncImage(
                        model = "$serverUrl/get_icon/$activeApp",
                        contentDescription = null,
                        modifier = Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(modifier = Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                        Text("—", fontSize = 24.sp)
                    }
                }
                Spacer(Modifier.width(16.dp))
                Column {
                    Text("小孩目前正在使用", fontSize = 12.sp, color = Color.Gray)
                    val activeName = apps.firstOrNull { it.packageName == activeApp }?.appName ?: activeApp.ifEmpty { "—" }
                    Text(activeName, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        if (errorMsg.isNotEmpty()) Text(errorMsg, color = Color.Red, fontSize = 12.sp)

        if (apps.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("等待小孩手機上傳資料中...", color = Color.Gray)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(apps.sortedByDescending { it.totalSeconds }, key = { it.packageName }) { app ->
                    AppRow(app = app, serverUrl = serverUrl, onLock = onLock, onUnlock = onUnlock)
                }
            }
        }
    }
}

@Composable
fun AppRow(app: ParentAppData, serverUrl: String, onLock: (String) -> Unit, onUnlock: (String) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (app.isLocked) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = "$serverUrl/get_icon/${app.packageName}",
                contentDescription = null,
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)),
                contentScale = ContentScale.Crop
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(app.appName + if (app.isLocked) " 🔒" else "", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(app.packageName, fontSize = 10.sp, color = Color.Gray)
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { if (app.isLocked) onUnlock(app.packageName) else onLock(app.packageName) },
                colors = ButtonDefaults.buttonColors(containerColor = if (app.isLocked) Color(0xFF16A34A) else Color(0xFFDC2626)),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)
            ) {
                Text(if (app.isLocked) "解鎖" else "鎖定", fontSize = 12.sp)
            }
        }
    }
}

// ================= ⚙️ 設定彈窗 (同時設定 Node 與 Spring) =================
@Composable
fun SettingsDialog(
    initialNodeUrl: String,
    initialSpringUrl: String,
    initialChildId: String,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var nodeUrl by remember { mutableStateOf(initialNodeUrl) }
    var springUrl by remember { mutableStateOf(initialSpringUrl) }
    var childId by remember { mutableStateOf(initialChildId) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("伺服器設定") },
        text = {
            Column {
                OutlinedTextField(
                    value = nodeUrl, onValueChange = { nodeUrl = it },
                    label = { Text("Node.js IP (App 控制)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = springUrl, onValueChange = { springUrl = it },
                    label = { Text("Spring Boot IP (功課監控)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = childId, onValueChange = { childId = it },
                    label = { Text("小孩 ID (如 child_01)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(nodeUrl, springUrl, childId) }) { Text("儲存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}