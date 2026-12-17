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
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

private const val SEARCH_CONSOLE_SCOPE = "https://www.googleapis.com/auth/webmasters.readonly"

private data class ScProperty(val siteUrl: String)
private data class ScMetric(
    val query: String, val clicks: Double, val impressions: Double,
    val ctr: Double, val position: Double
)

@Composable
fun SearchConsoleScreen(
    activity: ComponentActivity,
    siteUrl: String,
    keywords: List<String>
) {
    var accessToken by remember { mutableStateOf<String?>(null) }
    var properties by remember { mutableStateOf<List<ScProperty>>(emptyList()) }
    var selectedProperty by remember(siteUrl) { mutableStateOf("") }
    var propertyManuallySelected by remember(siteUrl) { mutableStateOf(false) }
    var propertyMenuExpanded by remember { mutableStateOf(false) }
    var metrics by remember { mutableStateOf<List<ScMetric>>(emptyList()) }
    var reportLoaded by remember(siteUrl) { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("برای دریافت آمار واقعی، حساب گوگل را متصل کن.") }
    val scope = rememberCoroutineScope()

    val resolutionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.data != null) {
            try {
                val auth = Identity.getAuthorizationClient(activity)
                    .getAuthorizationResultFromIntent(result.data!!)
                val token = auth.accessToken
                if (!token.isNullOrBlank()) {
                    accessToken = token
                    message = "مجوز گوگل دریافت شد؛ در حال خواندن سایت‌ها..."
                } else {
                    message = "گوگل صفحه مجوز را بست، اما توکن دسترسی برنگرداند. دوباره اتصال را انجام بده."
                }
            } catch (e: Exception) {
                val detail = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                message = "دریافت نتیجه مجوز گوگل ناموفق بود: $detail"
            }
        } else {
            message = if (result.resultCode == android.app.Activity.RESULT_CANCELED) {
                "فرایند مجوز گوگل بدون تأیید کامل شد یا صفحه مجوز بسته شد. برای ادامه دوباره اتصال را بزن."
            } else {
                "گوگل پاسخ مجوز را برنگرداند (کد ${result.resultCode}). دوباره تلاش کن."
            }
        }
    }

    fun loadProperties(token: String) {
        loading = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { fetchSearchConsoleSites(token) }
                properties = result
                val matched = result.firstOrNull { propertyMatchesSite(it.siteUrl, siteUrl) }
                selectedProperty = matched?.siteUrl.orEmpty()
                propertyManuallySelected = false
                metrics = emptyList()
                reportLoaded = false
                message = when {
                    result.isEmpty() ->
                        "اتصال برقرار شد، اما هیچ سایتی برای این حساب در Search Console پیدا نشد. دسترسی حساب و مالکیت سایت را بررسی کن."
                    matched == null ->
                        "اتصال گوگل موفق بود و ${result.size} سایت پیدا شد، اما دامنه ${siteUrl} تطبیق خودکار نداشت. سایت درست را از فهرست انتخاب کن."
                    else ->
                        "اتصال موفق؛ سایت مرتبط با ${siteUrl} انتخاب شد."
                }
            } catch (e: Exception) {
                message = e.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "دریافت فهرست سایت‌های Search Console ناموفق بود."
            } finally { loading = false }
        }
    }

    LaunchedEffect(accessToken, siteUrl) {
        properties = emptyList()
        selectedProperty = ""
        propertyManuallySelected = false
        metrics = emptyList()
        reportLoaded = false
        val token = accessToken?.takeIf { it.isNotBlank() }
        if (token != null) loadProperties(token)
    }

    PageFrame {
        Header("رتبه واقعی گوگل", "گزارش مستقیم از Google Search Console", Icons.Rounded.CloudSync)
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("اتصال حساب گوگل", color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Text(message, color = Muted, fontSize = 12.sp)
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
                                } else if (!auth.accessToken.isNullOrBlank()) {
                                    accessToken = auth.accessToken
                                    message = "مجوز گوگل دریافت شد؛ در حال خواندن سایت‌ها..."
                                } else {
                                    message = "گوگل مجوز را بدون توکن دسترسی برگرداند. دوباره اتصال را انجام بده."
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
            Box {
                OutlinedButton(
                    onClick = { propertyMenuExpanded = true },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !loading
                ) {
                    Text(
                        selectedProperty.ifBlank { "انتخاب سایت از فهرست Search Console" },
                        modifier = Modifier.weight(1f),
                        maxLines = 2
                    )
                    Icon(Icons.Rounded.ExpandMore, contentDescription = "انتخاب سایت")
                }
                DropdownMenu(
                    expanded = propertyMenuExpanded,
                    onDismissRequest = { propertyMenuExpanded = false },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    properties.forEach { property ->
                        DropdownMenuItem(
                            text = { Text(property.siteUrl) },
                            onClick = {
                                selectedProperty = property.siteUrl
                                propertyManuallySelected = true
                                propertyMenuExpanded = false
                                metrics = emptyList()
                                reportLoaded = false
                                message = "سایت ${property.siteUrl} انتخاب شد؛ گزارش را دریافت کن."
                            }
                        )
                    }
                }
            }
            if (selectedProperty.isBlank()) {
                InfoPanel(
                    "انتخاب سایت ضروری است",
                    "دامنه این پروفایل به‌طور خودکار با سایت‌های گوگل تطبیق پیدا نکرد. از فهرست بالا دقیقاً همان Property مربوط به سایت را انتخاب کن تا آمار دامنه دیگری نمایش داده نشود.",
                    Icons.Rounded.Key, Cyan
                )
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
                            reportLoaded = true
                            message = if (metrics.isEmpty()) "درخواست موفق بود، اما برای این بازه ردیفی برنگشت."
                                else "گزارش واقعی دریافت شد؛ ${metrics.size} عبارت جستجو."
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
            if (reportLoaded && metrics.isEmpty()) {
                InfoPanel(
                    "برای این بازه ردیفی گزارش نشد",
                    "اتصال و دسترسی برقرار است، اما Search Console برای این Property در بازه انتخابی عبارت قابل‌نمایشی برنگردانده است. ممکن است سایت هنوز داده کافی نداشته باشد یا داده‌ها با تأخیر آماده شوند.",
                    Icons.Rounded.Info, Cyan
                )
            }
            if (metrics.isNotEmpty()) {
                val matchedKeywords = keywords.filter { keyword ->
                    metrics.any { row -> row.query.trim().equals(keyword.trim(), ignoreCase = true) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricCard(
                        "کلیک عبارات دریافتی",
                        metrics.sumOf { it.clicks }.toInt().toString(),
                        Icons.Rounded.Key,
                        Modifier.weight(1f)
                    )
                    MetricCard(
                        "نمایش عبارات دریافتی",
                        metrics.sumOf { it.impressions }.toInt().toString(),
                        Icons.Rounded.CloudSync,
                        Modifier.weight(1f)
                    )
                }
                if (keywords.isNotEmpty()) {
                    InfoPanel(
                        "کلمات پیگیری‌شده",
                        "${matchedKeywords.size} از ${keywords.size} عبارت ذخیره‌شده در داده‌های این بازه پیدا شد. عبارت‌های بدون ردیف، در گزارش دریافتی گوگل موجود نیستند؛ ممکن است نمایش آن‌ها کم یا صفر باشد.",
                        Icons.Rounded.Key, Cyan
                    )
                }
                Text(
                    "عبارت‌های جستجوی گزارش‌شده در Google Search Console",
                    color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 520.dp)
                ) {
                    items(metrics) { row ->
                        val isTracked = keywords.any {
                            it.trim().equals(row.query.trim(), ignoreCase = true)
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Panel),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    row.query,
                                    color = if (isTracked) Mint else Color.White,
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                                )
                                Text(
                                    "کلیک: ${row.clicks.toInt()}  •  نمایش: ${row.impressions.toInt()}  •  CTR: ${"%.1f".format(row.ctr * 100)}٪  •  میانگین جایگاه: ${"%.1f".format(row.position)}",
                                    color = Muted, fontSize = 11.sp
                                )
                                if (isTracked) Text("کلمه ثبت‌شده برای پیگیری", color = Mint, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
            Text("بازه گزارش: ۲۸ روز کامل اخیر. «میانگین جایگاه» شاخص تجمیعی Search Console است؛ رتبه ثابت و لحظه‌ای برای همه کاربران نیست و با مکان، دستگاه و جستجو تغییر می‌کند.", color = Muted, fontSize = 10.sp)
        }
    }
}

private fun propertyMatchesSite(property: String, configuredSite: String): Boolean {
    fun hostOf(value: String): String? {
        val raw = value.trim()
        val candidate = if (raw.startsWith("sc-domain:", ignoreCase = true)) raw.substringAfter(':') else raw
        val host = runCatching {
            URL(if (candidate.startsWith("http://", true) || candidate.startsWith("https://", true)) candidate else "https://$candidate").host
        }.getOrNull()
        return host?.lowercase(Locale.ROOT)?.removePrefix("www.")?.trimEnd('.')
    }

    val propertyHost = hostOf(property) ?: return false
    val configuredHost = hostOf(configuredSite) ?: return false
    return if (property.startsWith("sc-domain:", ignoreCase = true)) {
        configuredHost == propertyHost || configuredHost.endsWith(".$propertyHost")
    } else {
        configuredHost == propertyHost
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
    // Search Console data may be delayed; request the last 28 complete days
    // ending three days ago. Calendar keeps compatibility with minSdk 24.
    val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    val endCalendar = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -3) }
    val startCalendar = (endCalendar.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -27) }
    val startDate = formatter.format(startCalendar.time)
    val endDate = formatter.format(endCalendar.time)
    val body = JSONObject()
        .put("startDate", startDate)
        .put("endDate", endDate)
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
