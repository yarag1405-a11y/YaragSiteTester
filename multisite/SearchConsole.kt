package ir.yarag.sitetester

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL
import java.time.LocalDate

private const val SEARCH_CONSOLE_SCOPE = "https://www.googleapis.com/auth/webmasters.readonly"

private data class ScProperty(val siteUrl: String)
private data class ScMetric(
    val query: String, val clicks: Double, val impressions: Double,
    val ctr: Double, val position: Double
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchConsoleScreen(
    activity: ComponentActivity,
    siteUrl: String,
    keywords: List<String>
) {
    var accessToken by remember { mutableStateOf<String?>(null) }
    var properties by remember { mutableStateOf<List<ScProperty>>(emptyList()) }
    var selectedProperty by remember { mutableStateOf("") }
    var metrics by remember { mutableStateOf<List<ScMetric>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("برای دریافت آمار واقعی، حساب گوگل را متصل کن.") }
    val scope = rememberCoroutineScope()

    val resolutionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK && result.data != null) {
            try {
                val auth = Identity.getAuthorizationClient(activity)
                    .getAuthorizationResultFromIntent(result.data!!)
                accessToken = auth.accessToken
                message = if (auth.accessToken.isNullOrBlank()) "مجوز دسترسی دریافت نشد." else "اتصال گوگل برقرار شد."
            } catch (e: Exception) {
                message = e.localizedMessage ?: "دریافت مجوز ناموفق بود."
            }
        } else {
            message = "درخواست دسترسی لغو شد."
        }
    }

    fun loadProperties(token: String) {
        loading = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { fetchSearchConsoleSites(token) }
                properties = result
                val host = runCatching { URL(if (siteUrl.startsWith("http")) siteUrl else "https://$siteUrl").host.removePrefix("www.") }.getOrDefault("")
                selectedProperty = result.firstOrNull {
                    it.siteUrl.contains(host, ignoreCase = true)
                }?.siteUrl ?: result.firstOrNull()?.siteUrl.orEmpty()
                message = if (result.isEmpty()) "هیچ سایت قابل دسترسی در Search Console پیدا نشد. مالکیت و دسترسی حساب را بررسی کن."
                    else "اتصال موفق؛ ${result.size} ویژگی Search Console دریافت شد."
            } catch (e: Exception) {
                message = e.localizedMessage ?: "دریافت فهرست سایت‌ها ناموفق بود."
            } finally { loading = false }
        }
    }

    LaunchedEffect(accessToken) {
        accessToken?.takeIf { it.isNotBlank() }?.let(::loadProperties)
    }

    PageFrame {
        Header("رتبه واقعی گوگل", "گزارش مستقیم از Google Search Console", Icons.Rounded.CloudSync)
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("اتصال حساب گوگل", color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Text(message, color = Muted, fontSize = androidx.compose.ui.unit.sp(12))
                Button(
                    onClick = {
                        message = "در انتظار تأیید گوگل..."
                        val request = AuthorizationRequest.builder()
                            .setRequestedScopes(listOf(Scope(SEARCH_CONSOLE_SCOPE)))
                            .build()
                        Identity.getAuthorizationClient(activity).authorize(request)
                            .addOnSuccessListener { auth ->
                                if (auth.hasResolution()) {
                                    try {
                                        resolutionLauncher.launch(
                                            IntentSenderRequest.Builder(auth.pendingIntent!!.intentSender).build()
                                        )
                                    } catch (e: Exception) {
                                        message = e.localizedMessage ?: "بازکردن صفحه مجوز ناموفق بود."
                                    }
                                } else {
                                    accessToken = auth.accessToken
                                }
                            }
                            .addOnFailureListener { e -> message = e.localizedMessage ?: "اتصال گوگل ناموفق بود." }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !loading,
                    colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink)
                ) { Text(if (accessToken == null) "اتصال به Google Search Console" else "اتصال مجدد حساب گوگل") }
            }
        }

        if (properties.isNotEmpty()) {
            Text("ویژگی سایت در Search Console", color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            var expanded by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                OutlinedTextField(
                    value = selectedProperty, onValueChange = {}, readOnly = true,
                    modifier = Modifier.menuAnchor().fillMaxWidth(),
                    label = { Text("سایت متصل‌شده") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) }
                )
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    properties.forEach { property ->
                        DropdownMenuItem(text = { Text(property.siteUrl) }, onClick = {
                            selectedProperty = property.siteUrl
                            expanded = false
                            metrics = emptyList()
                        })
                    }
                }
            }
            Button(
                onClick = {
                    val token = accessToken ?: return@Button
                    loading = true
                    message = "در حال دریافت داده‌های گوگل..."
                    scope.launch {
                        try {
                            metrics = withContext(Dispatchers.IO) {
                                querySearchAnalytics(token, selectedProperty)
                            }
                            message = "گزارش دریافت شد؛ ${metrics.size} عبارت جستجو."
                        } catch (e: Exception) {
                            message = e.localizedMessage ?: "دریافت گزارش ناموفق بود."
                        } finally { loading = false }
                    }
                },
                enabled = !loading && selectedProperty.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink)
            ) {
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), color = Ink)
                else Icon(Icons.Rounded.CloudSync, null)
                Spacer(Modifier.width(8.dp))
                Text("دریافت رتبه و آمار ۲۸ روز اخیر")
            }
            if (metrics.isNotEmpty()) {
                val visible = if (keywords.isEmpty()) metrics else metrics.filter { row ->
                    keywords.any { it.equals(row.query, ignoreCase = true) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricCard("کلیک", visible.sumOf { it.clicks }.toInt().toString(), Icons.Rounded.Key, Modifier.weight(1f))
                    MetricCard("نمایش", visible.sumOf { it.impressions }.toInt().toString(), Icons.Rounded.CloudSync, Modifier.weight(1f))
                }
                Text(
                    if (keywords.isEmpty()) "عبارت‌های جستجوی ثبت‌شده" else "نتایج منطبق با کلمات ذخیره‌شده",
                    color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
                if (visible.isEmpty()) InfoPanel("داده‌ای برای کلمات ذخیره‌شده نیست", "ممکن است گوگل این عبارت‌ها را در بازه انتخابی نمایش نداده باشد. فهرست کامل عبارت‌های دریافتی را در کلمات کلیدی ببین.", Icons.Rounded.Key, Cyan)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 520.dp)) {
                    items(visible) { row ->
                        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)) {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(row.query, color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                Text("کلیک: ${row.clicks.toInt()}  •  نمایش: ${row.impressions.toInt()}  •  CTR: ${"%.1f".format(row.ctr * 100)}٪  •  میانگین جایگاه: ${"%.1f".format(row.position)}", color = Muted, fontSize = androidx.compose.ui.unit.sp(11))
                            }
                        }
                    }
                }
            }
            Text("بازه گزارش: ۲۸ روز کامل اخیر؛ جایگاه، میانگین عملکرد جستجو است و ممکن است با توجه به زمان، مکان و دستگاه متفاوت باشد.", color = Muted, fontSize = androidx.compose.ui.unit.sp(10))
        }
    }
}

private fun fetchSearchConsoleSites(token: String): List<ScProperty> {
    val json = googleRequest("https://www.googleapis.com/webmasters/v3/sites", token, null)
    val array = json.optJSONArray("siteEntry") ?: return emptyList()
    return (0 until array.length()).mapNotNull { i ->
        array.optJSONObject(i)?.optString("siteUrl")?.takeIf { it.isNotBlank() }?.let(::ScProperty)
    }
}

private fun querySearchAnalytics(token: String, site: String): List<ScMetric> {
    val end = LocalDate.now().minusDays(3)
    val start = end.minusDays(27)
    val body = JSONObject()
        .put("startDate", start.toString())
        .put("endDate", end.toString())
        .put("dimensions", org.json.JSONArray().put("query"))
        .put("rowLimit", 1000)
    val encodedSite = URLEncoder.encode(site, "UTF-8")
    val json = googleRequest(
        "https://www.googleapis.com/webmasters/v3/sites/$encodedSite/searchAnalytics/query",
        token, body
    )
    val rows = json.optJSONArray("rows") ?: return emptyList()
    return (0 until rows.length()).mapNotNull { i ->
        val row = rows.optJSONObject(i) ?: return@mapNotNull null
        val keys = row.optJSONArray("keys") ?: return@mapNotNull null
        ScMetric(
            query = keys.optString(0),
            clicks = row.optDouble("clicks"),
            impressions = row.optDouble("impressions"),
            ctr = row.optDouble("ctr"),
            position = row.optDouble("position")
        )
    }
}

private fun googleRequest(endpoint: String, token: String, body: JSONObject?): JSONObject {
    val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
        requestMethod = if (body == null) "GET" else "POST"
        connectTimeout = 20000
        readTimeout = 30000
        setRequestProperty("Authorization", "Bearer $token")
        setRequestProperty("Accept", "application/json")
        if (body != null) {
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
    }
    try {
        if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            val detail = runCatching { JSONObject(text).optJSONObject("error")?.optString("message") }.getOrNull()
            throw IllegalStateException(detail?.takeIf { it.isNotBlank() } ?: "خطای Google API ($code)")
        }
        return JSONObject(text)
    } finally { connection.disconnect() }
}
