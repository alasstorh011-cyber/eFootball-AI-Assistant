package com.example.efootballai

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AssistantScreen() }
    }
}

@Composable
private fun AssistantScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("local_settings", Context.MODE_PRIVATE) }
    var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
    var imageUri by remember { mutableStateOf<Uri?>(null) }
    var result by remember { mutableStateOf("اختَر صورة من eFootball، مثل التشكيلة أو إحصائيات المباراة، ثم اطلب تحليلها.") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { imageUri = it }

    MaterialTheme {
        Scaffold { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(18.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("مساعد eFootball الذكي", style = MaterialTheme.typography.headlineMedium)
                Text("حلّل صور التشكيلة واللاعبين ونتائج المباريات واحصل على اقتراحات تكتيكية.")
                OutlinedTextField(value = apiKey, onValueChange = {
                    apiKey = it
                    prefs.edit().putString("api_key", it.trim()).apply()
                }, label = { Text("مفتاح OpenAI API") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Text("المفتاح يُحفظ على هذا الهاتف فقط. لا تضعه في GitHub ولا ترسله لأي شخص. استخدام واجهة API قد يترتب عليه رسوم منفصلة.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = { picker.launch("image/*") }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (imageUri == null) "اختيار صورة من المعرض" else "تغيير الصورة")
                }
                Button(enabled = imageUri != null && apiKey.isNotBlank() && !busy, onClick = {
                    val uri = imageUri
                    val key = apiKey.trim()
                    if (uri != null) {
                        busy = true
                        result = "جاري تحليل الصورة..."
                        scope.launch {
                            result = try { analyzeImage(context, uri, key) }
                            catch (e: Exception) { "تعذّر التحليل: ${e.message ?: "خطأ غير معروف"}" }
                            busy = false
                        }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "جاري التحليل..." else "حلّل الصورة") }
                HorizontalDivider()
                Text("نتيجة التحليل", style = MaterialTheme.typography.titleLarge)
                Text(result)
                Text("ملاحظة: التطبيق لا يتصل بلعبة eFootball مباشرةً ولا يقرأ بياناتها تلقائيًا. أنت تختار الصور بنفسك.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private suspend fun analyzeImage(context: Context, uri: Uri, apiKey: String): String = withContext(Dispatchers.IO) {
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: throw IllegalStateException("لم أستطع قراءة الصورة")
    if (bytes.size > 12 * 1024 * 1024) throw IllegalArgumentException("حجم الصورة أكبر من 12 ميجابايت")
    val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
    val dataUrl = "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    val content = JSONArray()
        .put(JSONObject().put("type", "input_text").put("text", "حلّل لقطة eFootball بالعربية. اشرح ما يظهر بوضوح، وقدّم اقتراحات عملية للتشكيلة أو التكتيك. لا تخمّن أي بيانات غير ظاهرة."))
        .put(JSONObject().put("type", "input_image").put("image_url", dataUrl))
    val body = JSONObject()
        .put("model", "gpt-4.1-mini")
        .put("input", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        .put("max_output_tokens", 900)
    val connection = (URL("https://api.openai.com/v1/responses").openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 30000
        readTimeout = 60000
        doOutput = true
        setRequestProperty("Authorization", "Bearer $apiKey")
        setRequestProperty("Content-Type", "application/json")
    }
    try {
        connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
        val response = stream.bufferedReader().use { it.readText() }
        if (connection.responseCode !in 200..299) {
            val message = runCatching { JSONObject(response).optJSONObject("error")?.optString("message") }.getOrNull()
            throw IllegalStateException(message ?: "خطأ من الخدمة (${connection.responseCode})")
        }
        val json = JSONObject(response)
        val output = json.optJSONArray("output") ?: JSONArray()
        val pieces = mutableListOf<String>()
        for (i in 0 until output.length()) {
            val item = output.optJSONObject(i) ?: continue
            val parts = item.optJSONArray("content") ?: continue
            for (j in 0 until parts.length()) {
                val part = parts.optJSONObject(j) ?: continue
                if (part.optString("type") == "output_text") pieces += part.optString("text")
            }
        }
        pieces.joinToString("\n\n").ifBlank { "لم يصل نص تحليل من الخدمة. جرّب صورة أوضح." }
    } finally { connection.disconnect() }
}
