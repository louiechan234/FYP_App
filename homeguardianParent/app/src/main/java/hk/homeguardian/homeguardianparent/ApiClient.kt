package hk.homeguardian.homeguardianparent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// ================= 原有：App 使用量模型 =================
data class ParentAppData(
    val packageName: String,
    val appName: String,
    val totalSeconds: Long,
    val isLocked: Boolean
)

// ================= 新增：Google Classroom 模型 =================
data class ClassroomCourse(val id: String, val name: String)

data class ClassroomAssignment(
    val id: String,
    val title: String,
    val state: String,      // e.g., TURNED_IN, CREATED
    val isDone: Boolean,
    val updateTime: String
)

object ApiClient {

    // ================= 原有：App 控制 API =================
    suspend fun getAllApps(baseUrl: String): List<ParentAppData> = withContext(Dispatchers.IO) {
        val conn = (URL("$baseUrl/get_all_apps").openConnection() as HttpURLConnection)
        try {
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext emptyList()

            val text = conn.inputStream.bufferedReader().readText()
            val arr = JSONArray(text)
            val list = mutableListOf<ParentAppData>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    ParentAppData(
                        packageName = o.optString("packageName"),
                        appName = o.optString("appName"),
                        totalSeconds = o.optLong("totalSeconds"),
                        isLocked = o.optBoolean("isLocked")
                    )
                )
            }
            list
        } finally {
            conn.disconnect()
        }
    }

    suspend fun getKidStatus(baseUrl: String): String = withContext(Dispatchers.IO) {
        val conn = (URL("$baseUrl/get_kid_status").openConnection() as HttpURLConnection)
        try {
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext "Unknown"
            val text = conn.inputStream.bufferedReader().readText()
            JSONObject(text).optString("currentActiveApp", "Unknown")
        } finally {
            conn.disconnect()
        }
    }

    suspend fun lock(baseUrl: String, pkg: String) = withContext(Dispatchers.IO) {
        val url = URL("$baseUrl/lock?package=${URLEncoder.encode(pkg, "UTF-8")}")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.responseCode
        } catch (_: Exception) {
        } finally {
            conn.disconnect()
        }
    }

    suspend fun unlock(baseUrl: String, pkg: String) = withContext(Dispatchers.IO) {
        val url = URL("$baseUrl/unlock?package=${URLEncoder.encode(pkg, "UTF-8")}")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.responseCode
        } catch (_: Exception) {
        } finally {
            conn.disconnect()
        }
    }

    // ================= 新增：Google Classroom API =================

    // 1. 取得課程列表
    suspend fun getCourses(springUrl: String, childId: String): List<ClassroomCourse> = withContext(Dispatchers.IO) {
        val conn = URL("$springUrl/api/classroom/courses/$childId").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext emptyList()

            val text = conn.inputStream.bufferedReader().readText()
            val json = JSONObject(text)
            val coursesArray = json.optJSONArray("courses") ?: return@withContext emptyList()

            val list = mutableListOf<ClassroomCourse>()
            for (i in 0 until coursesArray.length()) {
                val o = coursesArray.getJSONObject(i)
                list.add(ClassroomCourse(o.optString("id"), o.optString("name")))
            }
            list
        } catch (e: Exception) {
            emptyList()
        } finally {
            conn.disconnect()
        }
    }

    // 2. 取得指定課程的所有作業與繳交狀態
    suspend fun getAssignments(springUrl: String, childId: String, courseId: String): List<ClassroomAssignment> = withContext(Dispatchers.IO) {
        try {
            val workConn = URL("$springUrl/api/classroom/work/$childId/$courseId").openConnection() as HttpURLConnection
            val subConn = URL("$springUrl/api/classroom/submissions/all/$childId/$courseId").openConnection() as HttpURLConnection

            val workText = if (workConn.responseCode == 200) workConn.inputStream.bufferedReader().readText() else "{}"
            val subText = if (subConn.responseCode == 200) subConn.inputStream.bufferedReader().readText() else "{}"

            workConn.disconnect()
            subConn.disconnect()

            val courseWorkList = JSONObject(workText).optJSONArray("courseWork")
            val submissions = JSONObject(subText).optJSONArray("studentSubmissions")

            val subMap = mutableMapOf<String, JSONObject>()
            if (submissions != null) {
                for (i in 0 until submissions.length()) {
                    val s = submissions.getJSONObject(i)
                    subMap[s.optString("courseWorkId")] = s
                }
            }

            val result = mutableListOf<ClassroomAssignment>()
            if (courseWorkList != null) {
                for (i in 0 until courseWorkList.length()) {
                    val work = courseWorkList.getJSONObject(i)
                    val workId = work.optString("id")
                    val sub = subMap[workId]

                    val state = sub?.optString("state") ?: "NEW"
                    val isDone = state == "TURNED_IN" || state == "RETURNED"
                    val updateTime = sub?.optString("updateTime") ?: ""

                    result.add(ClassroomAssignment(workId, work.optString("title"), state, isDone, updateTime))
                }
            }
            // 依完成狀態排序（未完成排前面）
            result.sortedBy { it.isDone }
        } catch (e: Exception) {
            emptyList()
        }
    }
}