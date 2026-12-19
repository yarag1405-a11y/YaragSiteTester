package ir.yarag.sitetester

import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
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
private data class ScMetric(val query: String, val clicks: Double, val impressions: Double, val ctr: Double, val position: Double)
private data class ScTotals(val clicks: Double, val impressions: Double, val ctr: Double, val position: Double)
private data class ScReport(val totals: ScTotals, val queries: List<ScMetric>, val startDate: String, val endDate: String)

@Composable
fun SearchConsoleScreen(activity: ComponentActivity, siteUrl: String, keywords: List<String>) {
    var accessToken by remember { mutableStateOf<String?>(null) }
    var properties by remember { mutableStateOf<List<ScProperty>>(emptyList()) }
    var selectedProperty by remember(siteUrl) { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<ScReport?>(null) }
    var days by remember { mutableIntStateOf(28) }
    var loaded by remember(siteUrl) { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("برای دریافت آمار واقعی، حساب گوگل را متصل کن.") }
    val scope = rememberCoroutineScope()

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.data != null) try {
            val auth = Identity.getAuthorizationClient(activity).getAuthorizationResultFromIntent(result.data!!)
            if (!auth.accessToken.isNullOrBlank()) { accessToken = auth.accessToken; message = "مجوز دریافت شد؛ سایت‌ها در حال بارگذاری‌اند." }
            else message = "گوگل توکن دسترسی برنگرداند."
        } catch (e: Exception) { message = "خطای مجوز: ${e.localizedMessage ?: e.javaClass.simpleName}" }
        else message = "نتیجه مجوز دریافت نشد (کد ${result.resultCode})."
    }

    fun loadProperties(token: String) {
        loading = true
        scope.launch {
            try {
                properties = withContext(Dispatchers.IO) { fetchSearchConsoleSites(token) }
                selectedProperty = properties.firstOrNull { propertyMatchesSite(it.siteUrl, siteUrl) }?.siteUrl.orEmpty()
                report = null; loaded = false
                message = when {
                    properties.isEmpty() -> "اتصال برقرار شد، اما هیچ Property برای این حساب پیدا نشد."
                    selectedProperty.isBlank() -> "${properties.size} سایت پیدا شد؛ Property یاراگ را از فهرست انتخاب کن."
                    else -> "اتصال موفق؛ Property سایت انتخاب شد."
                }
            } catch (e: Exception) { message = e.localizedMessage ?: "دریافت سایت‌ها ناموفق بود." }
            finally { loading = false }
        }
    }

    LaunchedEffect(accessToken, siteUrl) {
        properties = emptyList(); selectedProperty = ""; report = null; loaded = false
        accessToken?.takeIf(String::isNotBlank)?.let(::loadProperties)
    }

    PageFrame {
        Header("رتبه واقعی گوگل", "گزارش مستقیم Google Search Console", Icons.Rounded.CloudSync)
        Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
            Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("اتصال حساب گوگل", color = Color.White)
                Text(message, color = Muted, fontSize = 12.sp)
                Button(onClick = {
                    message = "در انتظار تأیید گوگل..."
                    val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SEARCH_CONSOLE_SCOPE))).build()
                    Identity.getAuthorizationClient(activity).authorize(request)
                        .addOnSuccessListener { auth ->
                            if (auth.hasResolution()) try {
                                launcher.launch(IntentSenderRequest.Builder(auth.pendingIntent!!.intentSender).build())
                            } catch (e: Exception) { message = e.localizedMessage ?: "بازکردن مجوز ناموفق بود." }
                            else if (!auth.accessToken.isNullOrBlank()) { accessToken = auth.accessToken; message = "مجوز دریافت شد." }
                            else message = "گوگل توکن دسترسی برنگرداند."
                        }
                        .addOnFailureListener { e -> message = e.localizedMessage ?: "اتصال گوگل ناموفق بود." }
                }, modifier = Modifier.fillMaxWidth(), enabled = !loading, colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink)) {
                    Text(if (accessToken == null) "اتصال به Google Search Console" else "اتصال مجدد حساب گوگل")
                }
                OutlinedButton(
                    onClick = {
                        loading = true
                        message = "در حال آزمایش مسیر ارتباط با API گوگل..."
                        scope.launch {
                            try {
                                message = withContext(Dispatchers.IO) { probeSearchConsoleEndpoint() }
                            } catch (e: Exception) {
                                message = "آزمایش ارتباط ناموفق بود: ${e.localizedMessage ?: e.javaClass.simpleName}"
                            } finally {
                                loading = false
                            }
                        }
                    },
                    enabled = !loading,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("آزمایش ارتباط با API گوگل")
                }
            }
        }
        if (properties.isNotEmpty()) {
            Box {
                OutlinedButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(selectedProperty.ifBlank { "انتخاب Property سایت" }, modifier = Modifier.weight(1f), maxLines = 2)
                    Icon(Icons.Rounded.ExpandMore, null)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    properties.forEach { p -> DropdownMenuItem(text = { Text(p.siteUrl) }, onClick = {
                        selectedProperty = p.siteUrl; menu = false; report = null; loaded = false
                    }) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = days == 28, onClick = { days = 28; report = null; loaded = false }, label = { Text("۲۸ روز") })
                FilterChip(selected = days == 90, onClick = { days = 90; report = null; loaded = false }, label = { Text("۹۰ روز") })
            }
            Button(onClick = {
                val token = accessToken ?: return@Button
                loading = true; message = "در حال دریافت آمار کل سایت و کلمات جستجو..."
                scope.launch {
                    try {
                        report = withContext(Dispatchers.IO) { querySearchAnalytics(token, selectedProperty, days) }
                        loaded = true
                        message = "گزارش آماده شد؛ ${report?.queries?.size ?: 0} عبارت قابل‌نمایش."
                    } catch (e: Exception) { message = e.localizedMessage ?: "دریافت گزارش ناموفق بود." }
                    finally { loading = false }
                }
            }, enabled = !loading && selectedProperty.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink)) {
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), color = Ink) else Icon(Icons.Rounded.CloudSync, null)
                Spacer(Modifier.width(8.dp)); Text("دریافت گزارش ${days} روز اخیر")
            }
        }
        val data = report
        if (loaded && data != null) {
            Text("آمار کل سایت (مستقل از جدول کلمات)", color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCard("کل کلیک‌ها", data.totals.clicks.toLong().toString(), Icons.Rounded.Key, Modifier.weight(1f))
                MetricCard("کل نمایش‌ها", data.totals.impressions.toLong().toString(), Icons.Rounded.CloudSync, Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCard("CTR کل", "${"%.2f".format(Locale.US, data.totals.ctr * 100)}٪", Icons.Rounded.Info, Modifier.weight(1f))
                MetricCard("میانگین جایگاه", "%.1f".format(Locale.US, data.totals.position), Icons.Rounded.Info, Modifier.weight(1f))
            }
            InfoPanel("بازه گزارش", "${data.startDate} تا ${data.endDate}. کلیک کل از گزارش بدون بُعد گرفته می‌شود؛ جمع عبارت‌های جدول ممکن است کمتر باشد، چون گوگل بعضی جستجوها را به دلایل حریم خصوصی پنهان می‌کند.", Icons.Rounded.Info, Cyan)
            val tracked = keywords.map(::normalizeQuery)
            val matches = data.queries.count { normalizeQuery(it.query) in tracked }
            if (keywords.isNotEmpty()) InfoPanel("کلمات پیگیری‌شده", "$matches از ${keywords.size} کلمه ذخیره‌شده در جدول قابل‌نمایش پیدا شد. نبودن عبارت به معنی رتبه صفر قطعی نیست.", Icons.Rounded.Key, Cyan)
            Text("عبارت‌های واقعی گوگل (${data.queries.size})", color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            if (data.queries.isEmpty()) InfoPanel("عبارت قابل‌نمایش نیست", "آمار کل سایت بالا دریافت شده، اما گوگل برای این بازه عبارتی را در جدول نشان نداده است.", Icons.Rounded.Info, Cyan)
            else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 560.dp)) {
                items(data.queries) { row ->
                    val isTracked = normalizeQuery(row.query) in tracked
                    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(row.query, color = if (isTracked) Mint else Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            Text("کلیک: ${row.clicks.toLong()} • نمایش: ${row.impressions.toLong()} • CTR: ${"%.2f".format(Locale.US, row.ctr * 100)}٪ • میانگین جایگاه: ${"%.1f".format(Locale.US, row.position)}", color = Muted, fontSize = 11.sp)
                            if (isTracked) Text("کلمه پیگیری‌شده", color = Mint, fontSize = 10.sp)
                        }
                    }
                }
            }
            Text("میانگین جایگاه، رتبه لحظه‌ای یا ثابت نیست.", color = Muted, fontSize = 10.sp)
        }
    }
}

private fun normalizeQuery(value: String) = value.trim().replace('ي','ی').replace('ك','ک').replace(Regex("\\s+")," ").lowercase(Locale.ROOT)

private fun propertyMatchesSite(property: String, configuredSite: String): Boolean {
    fun host(value: String): String? {
        val raw = value.trim().let { if (it.startsWith("sc-domain:", true)) it.substringAfter(':') else it }
        return runCatching { URL(if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) raw else "https://$raw").host.lowercase(Locale.ROOT).removePrefix("www.").trimEnd('.') }.getOrNull()
    }
    val p = host(property) ?: return false; val c = host(configuredSite) ?: return false
    return if (property.startsWith("sc-domain:", true)) c == p || c.endsWith(".$p") else c == p
}

private fun fetchSearchConsoleSites(token: String): List<ScProperty> {
    val a = googleRequest("https://www.googleapis.com/webmasters/v3/sites", token, null).optJSONArray("siteEntry") ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("siteUrl")?.takeIf(String::isNotBlank)?.let(::ScProperty) }
}

private fun querySearchAnalytics(token: String, site: String, days: Int): ScReport {
    val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    val end = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -3) }
    val start = (end.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -(days - 1)) }
    val startDate = fmt.format(start.time); val endDate = fmt.format(end.time)
    val endpoint = "https://www.googleapis.com/webmasters/v3/sites/${URLEncoder.encode(site, "UTF-8")}/searchAnalytics/query"
    fun request(withQuery: Boolean): JSONObject {
        val body = JSONObject().put("startDate", startDate).put("endDate", endDate).put("rowLimit", 25000)
        if (withQuery) body.put("dimensions", org.json.JSONArray().put("query"))
        return googleRequest(endpoint, token, body)
    }
    val total = request(false).optJSONArray("rows")?.optJSONObject(0)
    val totals = ScTotals(total?.optDouble("clicks") ?: 0.0, total?.optDouble("impressions") ?: 0.0, total?.optDouble("ctr") ?: 0.0, total?.optDouble("position") ?: 0.0)
    val rows = request(true).optJSONArray("rows")
    val queries = if (rows == null) emptyList() else (0 until rows.length()).mapNotNull { i ->
        val row = rows.optJSONObject(i) ?: return@mapNotNull null
        val keys = row.optJSONArray("keys") ?: return@mapNotNull null
        ScMetric(keys.optString(0), row.optDouble("clicks"), row.optDouble("impressions"), row.optDouble("ctr"), row.optDouble("position"))
    }
    return ScReport(totals, queries, startDate, endDate)
}

private fun probeSearchConsoleEndpoint(): String {
    val c = (URL("https://www.googleapis.com/webmasters/v3/sites").openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 15000
        readTimeout = 15000
        instanceFollowRedirects = true
        useCaches = false
        setRequestProperty("Accept", "application/json")
        setRequestProperty("User-Agent", "YaragSiteTester/3.2.1 Android")
    }
    try {
        val code = c.responseCode
        val contentType = c.getHeaderField("Content-Type").orEmpty()
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code == 401) {
            return "ارتباط گوشی با Search Console API برقرار است. پاسخ 401 در این آزمایش طبیعی است، چون بدون ورود حساب انجام شد. حالا باید مجوز حساب و تنظیمات پروژه گوگل بررسی شود."
        }
        if (code == 403 && contentType.contains("html", true)) {
            return "مسیر درخواست تا Google API با 403 و صفحه HTML مسدود شده است؛ این پاسخ خطای استاندارد JSON مربوط به مجوز Search Console نیست. شبکه اینترنت، VPN یا محدودیت دسترسی سرویس گوگل را بررسی کن و همین آزمایش را با اینترنت دیگری تکرار کن."
        }
        val apiError = runCatching { JSONObject(text).optJSONObject("error") }.getOrNull()
        val detail = apiError?.optString("message")?.takeIf { it.isNotBlank() && it != "null" }
        return when {
            code in 200..299 -> "ارتباط با Google API برقرار است (HTTP $code)."
            code == 403 -> "ارتباط با سرویس برقرار است، اما API درخواست ناشناس را رد کرد (HTTP 403). پاسخ: ${detail ?: "جزئیات JSON موجود نیست"}"
            else -> "پاسخ آزمایش Google API: HTTP $code، نوع محتوا: ${contentType.ifBlank { "نامشخص" }}. ${detail.orEmpty()}"
        }
    } finally {
        c.disconnect()
    }
}

private fun googleRequest(endpoint: String, token: String, body: JSONObject?): JSONObject {
    val c = (URL(endpoint).openConnection() as HttpURLConnection).apply {
        requestMethod = if (body == null) "GET" else "POST"
        connectTimeout = 20000
        readTimeout = 30000
        instanceFollowRedirects = true
        useCaches = false
        setRequestProperty("Authorization", "Bearer $token")
        setRequestProperty("Accept", "application/json")
        setRequestProperty("User-Agent", "YaragSiteTester/3.2.1 Android")
        if (body != null) {
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
    }
    try {
        if (body != null) c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        val contentType = c.getHeaderField("Content-Type").orEmpty()
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            val errorObject = runCatching { JSONObject(text).optJSONObject("error") }.getOrNull()
            val detail = errorObject?.optString("message")?.takeIf { it.isNotBlank() && it != "null" }
            val reason = errorObject?.optJSONArray("errors")?.optJSONObject(0)?.optString("reason").orEmpty()
            val friendly = when {
                code == 401 -> "توکن گوگل معتبر یا فعال نیست؛ دوباره حساب را متصل کن."
                code == 403 && contentType.contains("html", true) ->
                    "گوگل به‌جای پاسخ JSON یک صفحه HTML با دسترسی ممنوع فرستاد. این معمولاً نشان‌دهنده مسدود شدن مسیر درخواست در شبکه یا درگاه Google API است، نه خطای عادی مجوز یک Property. دکمه «آزمایش ارتباط با API گوگل» را بزن و در صورت لزوم با اینترنت دیگری امتحان کن."
                reason.equals("accessNotConfigured", true) || reason.equals("SERVICE_DISABLED", true) ->
                    "Search Console API در پروژه Google Cloud فعال نیست. آن را در پروژه متصل به همین OAuth فعال کن."
                reason.equals("insufficientPermissions", true) ->
                    "حساب گوگل برای این Property دسترسی کافی ندارد یا مجوز خواندن Search Console اعطا نشده است."
                code == 403 -> detail ?: "درخواست از طرف Google API رد شد؛ دسترسی API و سطح دسترسی حساب را بررسی کن."
                code == 429 -> "محدودیت تعداد درخواست‌های Google API اعمال شده است؛ کمی بعد دوباره امتحان کن."
                code >= 500 -> "سرویس گوگل موقتاً خطا داده است؛ کمی بعد دوباره امتحان کن."
                else -> detail ?: "درخواست Google API ناموفق بود."
            }
            throw IllegalStateException("خطای Google API (HTTP $code): $friendly")
        }
        return JSONObject(text)
    } finally {
        c.disconnect()
    }
}
