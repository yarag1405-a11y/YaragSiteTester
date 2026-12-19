package ir.yarag.sitetester

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

val Ink = Color(0xFF0A1020)
val Panel = Color(0xFF121C31)
val Panel2 = Color(0xFF182640)
val Mint = Color(0xFF58E0C1)
val Cyan = Color(0xFF63B8FF)
val Muted = Color(0xFF91A2BC)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(10, 16, 32)
        window.navigationBarColor = android.graphics.Color.rgb(10, 16, 32)
        setContent { YaragApp() }
    }
}

data class AuditResult(
    val url: String, val title: String, val description: String, val h1: String,
    val words: Int, val images: Int, val missingAlt: Int, val links: Int,
    val https: Boolean, val score: Int, val checkedAt: String
)

data class SiteProfile(
    val id: String, val name: String, val url: String,
    val keywords: List<String> = emptyList(),
    val lastAudit: AuditResult? = null
)

private fun loadSites(prefs: android.content.SharedPreferences): List<SiteProfile> {
    val raw = prefs.getString("sites_json", null)
    if (!raw.isNullOrBlank()) {
        try {
            val array = JSONArray(raw)
            val loaded = mutableListOf<SiteProfile>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val terms = obj.optJSONArray("keywords") ?: JSONArray()
                val keywords = (0 until terms.length()).mapNotNull { terms.optString(it).takeIf(String::isNotBlank) }
                loaded.add(
                    SiteProfile(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        name = obj.optString("name", "وب‌سایت"),
                        url = obj.optString("url", "https://example.com"),
                        keywords = keywords,
                        lastAudit = readAudit(obj.optJSONObject("lastAudit"))
                    )
                )
            }
            if (loaded.isNotEmpty()) return loaded
        } catch (_: Exception) {
            // Recover from damaged data with a safe default profile.
        }
    }

    // Migrate the original single-site preferences without losing the saved URL or keywords.
    val oldUrl = prefs.getString("site", "https://www.yarag.ir") ?: "https://www.yarag.ir"
    val oldKeywords = prefs.getString("keywords", "") ?: ""
    return listOf(
        SiteProfile(
            id = "yarag-default",
            name = "یاراگ",
            url = oldUrl,
            keywords = oldKeywords.lines().map(String::trim).filter(String::isNotBlank).distinct()
        )
    )
}

private fun readAudit(obj: JSONObject?): AuditResult? {
    if (obj == null) return null
    return try {
        AuditResult(
            url = obj.optString("url"),
            title = obj.optString("title"),
            description = obj.optString("description"),
            h1 = obj.optString("h1"),
            words = obj.optInt("words"),
            images = obj.optInt("images"),
            missingAlt = obj.optInt("missingAlt"),
            links = obj.optInt("links"),
            https = obj.optBoolean("https"),
            score = obj.optInt("score"),
            checkedAt = obj.optString("checkedAt")
        )
    } catch (_: Exception) {
        null
    }
}

private fun writeAudit(audit: AuditResult): JSONObject = JSONObject().apply {
    put("url", audit.url)
    put("title", audit.title)
    put("description", audit.description)
    put("h1", audit.h1)
    put("words", audit.words)
    put("images", audit.images)
    put("missingAlt", audit.missingAlt)
    put("links", audit.links)
    put("https", audit.https)
    put("score", audit.score)
    put("checkedAt", audit.checkedAt)
}

private fun saveSites(prefs: android.content.SharedPreferences, sites: List<SiteProfile>, activeId: String) {
    val array = JSONArray()
    sites.forEach { site ->
        val terms = JSONArray()
        site.keywords.forEach(terms::put)
        val obj = JSONObject()
            .put("id", site.id)
            .put("name", site.name)
            .put("url", site.url)
            .put("keywords", terms)
        if (site.lastAudit != null) obj.put("lastAudit", writeAudit(site.lastAudit))
        array.put(obj)
    }
    prefs.edit()
        .putString("sites_json", array.toString())
        .putString("active_site_id", activeId)
        .apply()
}

private fun cleanUrl(value: String): String {
    val trimmed = value.trim()
    return if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) trimmed
    else "https://$trimmed"
}

@Composable
fun YaragApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("yarag_seo", Context.MODE_PRIVATE) }
    var sites by remember { mutableStateOf(loadSites(prefs)) }
    var activeSiteId by remember {
        mutableStateOf(prefs.getString("active_site_id", null) ?: sites.first().id)
    }
    var tab by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val activeSite = sites.firstOrNull { it.id == activeSiteId } ?: sites.first()

    LaunchedEffect(sites, activeSiteId) {
        val safeId = sites.firstOrNull { it.id == activeSiteId }?.id ?: sites.first().id
        if (safeId != activeSiteId) activeSiteId = safeId
        saveSites(prefs, sites, safeId)
    }

    fun updateSite(updated: SiteProfile) {
        sites = sites.map { if (it.id == updated.id) updated else it }
    }

    fun updateActive(transform: (SiteProfile) -> SiteProfile) {
        val id = activeSiteId
        sites = sites.map { if (it.id == id) transform(it) else it }
    }

    fun startAudit(rawUrl: String) {
        val targetId = activeSiteId
        val normalized = cleanUrl(rawUrl)
        updateActive { it.copy(url = normalized) }
        busy = true
        error = ""
        scope.launch {
            try {
                val report = scanSite(normalized)
                sites = sites.map { if (it.id == targetId) it.copy(url = report.url, lastAudit = report) else it }
            } catch (e: Exception) {
                error = e.localizedMessage ?: "بررسی سایت انجام نشد."
            } finally {
                busy = false
            }
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Ink, surface = Panel, primary = Mint, secondary = Cyan,
            onBackground = Color.White, onSurface = Color.White, surfaceVariant = Panel2
        )
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Scaffold(
                containerColor = Ink,
                bottomBar = {
                    NavigationBar(containerColor = Color(0xFF0E1729), contentColor = Color.White) {
                        val labels = listOf("خانه", "کلمات", "تحلیل", "خزش", "سایت‌ها", "رتبه گوگل")
                        val icons = listOf(Icons.Rounded.Dashboard, Icons.Rounded.Key, Icons.Rounded.Search, Icons.Rounded.Radar, Icons.Rounded.Settings, Icons.Rounded.CloudSync)
                        labels.forEachIndexed { index, label ->
                            NavigationBarItem(
                                selected = tab == index,
                                onClick = { tab = index },
                                icon = { Icon(icons[index], null) },
                                label = { Text(label, fontSize = 11.sp) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = Mint, selectedTextColor = Mint,
                                    indicatorColor = Color(0xFF20394A),
                                    unselectedIconColor = Muted, unselectedTextColor = Muted
                                )
                            )
                        }
                    }
                }
            ) { padding ->
                Column(Modifier.fillMaxSize().padding(padding)) {
                    SitePicker(sites, activeSite, onSelect = { activeSiteId = it })
                    AnimatedContent(tab, modifier = Modifier.weight(1f), label = "main_tabs") { page ->
                        when (page) {
                            0 -> HomeScreen(activeSite, busy, error, onScan = ::startAudit, onOpenAudit = { tab = 2 })
                            1 -> KeywordsScreen(
                                activeSite,
                                onChange = { terms -> updateActive { it.copy(keywords = terms) } },
                                onSearch = { openGoogleSearch(context, it) }
                            )
                            2 -> AuditScreen(activeSite.lastAudit, busy, error, onScan = { startAudit(activeSite.url) })
                            3 -> CrawlScreen(
                                siteId = activeSite.id,
                                siteName = activeSite.name,
                                siteUrl = activeSite.url
                            )
                            4 -> SiteManagerScreen(
                                sites = sites,
                                activeId = activeSiteId,
                                onSelect = { activeSiteId = it },
                                onSave = ::updateSite,
                                onAdd = { name, url ->
                                    val newSite = SiteProfile(UUID.randomUUID().toString(), name, cleanUrl(url))
                                    sites = sites + newSite
                                    activeSiteId = newSite.id
                                },
                                onDelete = { id ->
                                    if (sites.size > 1) {
                                        sites = sites.filterNot { it.id == id }
                                        if (activeSiteId == id) activeSiteId = sites.first().id
                                    }
                                }
                            )
                            else -> SearchConsoleScreen(
                                activity = context as ComponentActivity,
                                siteUrl = activeSite.url,
                                keywords = activeSite.keywords
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SitePicker(sites: List<SiteProfile>, active: SiteProfile, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().background(Color(0xFF0E1729)).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Text("سایت فعال", color = Muted, fontSize = 10.sp)
            Text(active.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
        }
        Box {
            TextButton(onClick = { expanded = true }) {
                Icon(Icons.Rounded.Language, null, tint = Mint)
                Spacer(Modifier.width(6.dp))
                Text("تغییر سایت", color = Mint)
                Icon(Icons.Rounded.ExpandMore, null, tint = Mint)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                sites.forEach { site ->
                    DropdownMenuItem(
                        text = { Text(site.name) },
                        leadingIcon = { if (site.id == active.id) Icon(Icons.Rounded.Check, null, tint = Mint) },
                        onClick = { onSelect(site.id); expanded = false }
                    )
                }
            }
        }
    }
}

@Composable
fun PageFrame(content: @Composable ColumnScope.() -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(Ink),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp)
    ) {
        item { Column(verticalArrangement = Arrangement.spacedBy(15.dp), content = content) }
    }
}

@Composable
private fun HomeScreen(site: SiteProfile, busy: Boolean, error: String, onScan: (String) -> Unit, onOpenAudit: () -> Unit) {
    var address by remember(site.id, site.url) { mutableStateOf(site.url) }
    PageFrame {
        Column {
            Text("YARAG  /  SEO STUDIO", color = Mint, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
            Text("مرکز فرمان سئو", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
            Text("تحلیل و گزارش هر وب‌سایت را جداگانه مدیریت کن.", color = Muted, fontSize = 13.sp)
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel2), shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text("تحلیل وب‌سایت: ${site.name}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("آدرس سایت", color = Muted, fontSize = 12.sp)
                OutlinedTextField(
                    value = address, onValueChange = { address = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), placeholder = { Text("https://example.com") },
                    colors = fieldColors()
                )
                Button(
                    onClick = { onScan(address) }, enabled = !busy && address.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(15.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink)
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(19.dp), color = Ink, strokeWidth = 2.dp)
                    else Icon(Icons.Rounded.Radar, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (busy) "در حال تحلیل سایت..." else "ذخیره آدرس و شروع تحلیل", fontWeight = FontWeight.Bold)
                }
            }
        }
        if (error.isNotBlank()) InfoPanel("تحلیل انجام نشد", error, Icons.Rounded.ErrorOutline, Color(0xFFFF9C9C))
        val report = site.lastAudit
        if (report != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                ScoreCard(report.score, Modifier.weight(1f))
                MetricCard("کلمات متن", report.words.toString(), Icons.Rounded.Article, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                MetricCard("تصاویر بدون توضیح", report.missingAlt.toString(), Icons.Rounded.ImageNotSupported, Modifier.weight(1f))
                MetricCard("پیوندهای صفحه", report.links.toString(), Icons.Rounded.Link, Modifier.weight(1f))
            }
            Text("آخرین بررسی: ${report.checkedAt}", color = Muted, fontSize = 11.sp)
            TextButton(onClick = onOpenAudit) { Text("مشاهده گزارش کامل ←", color = Mint) }
        } else {
            InfoPanel("هنوز گزارشی ثبت نشده", "با شروع تحلیل، عنوان صفحه، توضیحات، H1، متن، تصاویر و پیوندها بررسی می‌شوند.", Icons.Rounded.Insights, Mint)
        }
        Text("اطلاعات اختصاصی این سایت", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            MetricCard("کلمات کلیدی", site.keywords.size.toString(), Icons.Rounded.Key, Modifier.weight(1f))
            MetricCard("گزارش ذخیره‌شده", if (report == null) "ندارد" else "دارد", Icons.Rounded.Assessment, Modifier.weight(1f))
        }
    }
}

@Composable
private fun KeywordsScreen(site: SiteProfile, onChange: (List<String>) -> Unit, onSearch: (String) -> Unit) {
    val value = site.keywords.joinToString("\n")
    val terms = site.keywords
    PageFrame {
        Header("کلمات کلیدی ${site.name}", "فهرست کلمات هر سایت مستقل ذخیره می‌شود.", Icons.Rounded.Key)
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(22.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("فهرست کلمات", color = Color.White, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = value,
                    onValueChange = { text -> onChange(text.lines().map(String::trim).filter(String::isNotBlank).distinct()) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
                    placeholder = { Text("هر عبارت را در یک خط وارد کن") },
                    minLines = 7, colors = fieldColors()
                )
                Text("${terms.size} عبارت ذخیره‌شده برای ${site.name}", color = Muted, fontSize = 12.sp)
            }
        }
        if (terms.isNotEmpty()) {
            Text("جستجوی جداگانه هر عبارت", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            terms.forEachIndexed { index, term ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(15.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 14.dp, end = 7.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("${index + 1}.", color = Mint, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(9.dp))
                        Text(term, color = Color.White, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                        IconButton(onClick = { onSearch(term) }) { Icon(Icons.Rounded.OpenInNew, "جستجو در گوگل", tint = Mint) }
                    }
                }
            }
        }
        InfoPanel(
            "نکته درباره جایگاه گوگل",
            "این دکمه فقط صفحه نتایج گوگل را باز می‌کند. برنامه کلیک یا بازدید مصنوعی نمی‌سازد و رتبه را حدس نمی‌زند. برای آمار معتبر هر سایت باید اتصال مستقل Search Console اضافه شود.",
            Icons.Rounded.Info, Cyan
        )
    }
}

private fun openGoogleSearch(context: Context, keyword: String) {
    val query = URLEncoder.encode(keyword.trim(), "UTF-8")
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$query")))
}

@Composable
private fun AuditScreen(result: AuditResult?, busy: Boolean, error: String, onScan: () -> Unit) {
    PageFrame {
        Header("گزارش فنی سایت", "نتیجه ذخیره‌شده برای سایت انتخاب‌شده.", Icons.Rounded.Analytics)
        Button(
            onClick = onScan, enabled = !busy, modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink),
            shape = RoundedCornerShape(15.dp)
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Ink, strokeWidth = 2.dp)
            else Icon(Icons.Rounded.Refresh, null)
            Spacer(Modifier.width(8.dp))
            Text(if (busy) "در حال بررسی..." else "به‌روزرسانی گزارش", fontWeight = FontWeight.Bold)
        }
        if (error.isNotBlank()) InfoPanel("خطا", error, Icons.Rounded.ErrorOutline, Color(0xFFFF9C9C))
        if (result == null) {
            InfoPanel("گزارشی موجود نیست", "برای مشاهده اطلاعات واقعی، تحلیل سایت انتخاب‌شده را اجرا کن.", Icons.Rounded.Info, Cyan)
        } else {
            ScoreCard(result.score, Modifier.fillMaxWidth())
            Text("جزئیات بررسی", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            AuditRow("عنوان صفحه", result.title.ifBlank { "یافت نشد" }, result.title.isNotBlank())
            AuditRow("توضیحات متا", if (result.description.isBlank()) "یافت نشد" else "${result.description.length} کاراکتر", result.description.isNotBlank())
            AuditRow("تیتر اصلی H1", result.h1.ifBlank { "یافت نشد" }, result.h1.isNotBlank())
            AuditRow("متن قابل مشاهده", "${result.words} کلمه", result.words >= 300)
            AuditRow("تصاویر بدون متن جایگزین", "${result.missingAlt} از ${result.images}", result.missingAlt == 0)
            AuditRow("پیوندهای صفحه", result.links.toString(), result.links > 0)
            AuditRow("اتصال امن HTTPS", if (result.https) "فعال" else "غیرفعال", result.https)
            val suggestions = buildList {
                if (result.title.isBlank()) add("برای صفحه یک عنوان یکتا و توصیفی تنظیم کن.")
                else if (result.title.length !in 30..60) add("طول عنوان ${result.title.length} کاراکتر است؛ آن را از نظر وضوح بازبینی کن.")
                if (result.description.isBlank()) add("توضیحات متای اختصاصی برای معرفی صفحه بنویس.")
                else if (result.description.length !in 70..160) add("توضیحات متا ${result.description.length} کاراکتر است؛ متن را کوتاه و دقیق کن.")
                if (result.h1.isBlank()) add("یک تیتر اصلی H1 مرتبط با موضوع صفحه اضافه کن.")
                if (result.words < 300) add("محتوای مفید صفحه کوتاه است؛ پاسخ کامل‌تری به نیاز کاربر بده.")
                if (result.missingAlt > 0) add("برای ${result.missingAlt} تصویر، متن جایگزین توصیفی ثبت کن.")
                if (result.links == 0) add("پیوندهای داخلی مرتبط به صفحات مهم سایت اضافه کن.")
            }
            Text("پیشنهادهای بهبود", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            if (suggestions.isEmpty()) InfoPanel("شاخص‌های پایه مناسب‌اند", "برای ارزیابی عملکرد و جایگاه جستجو از داده‌های Search Console استفاده کن.", Icons.Rounded.CheckCircle, Mint)
            else suggestions.forEachIndexed { index, item -> InfoPanel("${index + 1}. اقدام پیشنهادی", item, Icons.Rounded.Lightbulb, Cyan) }
            Text("آدرس: ${result.url}", color = Muted, fontSize = 11.sp)
            Text("زمان بررسی: ${result.checkedAt}", color = Muted, fontSize = 11.sp)
        }
        Text("این گزارش بررسی فنی اولیه یک صفحه است و جایگزین داده‌های Search Console یا خزش کامل سایت نیست.", color = Muted, fontSize = 11.sp)
    }
}

@Composable
private fun SiteManagerScreen(
    sites: List<SiteProfile>,
    activeId: String,
    onSelect: (String) -> Unit,
    onSave: (SiteProfile) -> Unit,
    onAdd: (String, String) -> Unit,
    onDelete: (String) -> Unit
) {
    var editing by remember { mutableStateOf<SiteProfile?>(null) }
    var showNew by remember { mutableStateOf(false) }
    PageFrame {
        Header("مدیریت وب‌سایت‌ها", "هر سایت تنظیمات، کلمات کلیدی و گزارش مستقل دارد.", Icons.Rounded.Settings)
        Button(
            onClick = { showNew = true }, modifier = Modifier.fillMaxWidth().height(48.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink),
            shape = RoundedCornerShape(14.dp)
        ) {
            Icon(Icons.Rounded.Add, null)
            Spacer(Modifier.width(7.dp))
            Text("افزودن وب‌سایت جدید", fontWeight = FontWeight.Bold)
        }
        sites.forEach { site ->
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(site.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text(site.url, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (site.id == activeId) Icon(Icons.Rounded.CheckCircle, "سایت فعال", tint = Mint)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { onSelect(site.id) }, modifier = Modifier.weight(1f)) {
                            Text(if (site.id == activeId) "سایت انتخاب‌شده" else "انتخاب سایت")
                        }
                        IconButton(onClick = { editing = site }) { Icon(Icons.Rounded.Edit, "ویرایش", tint = Cyan) }
                        IconButton(onClick = { onDelete(site.id) }, enabled = sites.size > 1) {
                            Icon(Icons.Rounded.Delete, "حذف", tint = Color(0xFFFF9C9C))
                        }
                    }
                    Text("${site.keywords.size} کلمه کلیدی  •  ${if (site.lastAudit == null) "بدون گزارش" else "دارای گزارش"}", color = Muted, fontSize = 10.sp)
                }
            }
        }
        InfoPanel(
            "ذخیره‌سازی روی دستگاه",
            "اطلاعات هر وب‌سایت و کلمات کلیدی آن جداگانه روی همین گوشی ذخیره می‌شود. گزارش عملکرد جستجو در بخش «رتبه گوگل» با اتصال حساب Search Console دریافت می‌شود.",
            Icons.Rounded.Security, Cyan
        )
    }

    if (showNew) {
        SiteDialog(
            title = "افزودن وب‌سایت",
            initialName = "",
            initialUrl = "https://",
            onDismiss = { showNew = false },
            onSave = { name, url -> onAdd(name, url); showNew = false }
        )
    }
    editing?.let { site ->
        SiteDialog(
            title = "ویرایش وب‌سایت",
            initialName = site.name,
            initialUrl = site.url,
            onDismiss = { editing = null },
            onSave = { name, url ->
                onSave(site.copy(name = name, url = cleanUrl(url)))
                editing = null
            }
        )
    }
}

@Composable
private fun SiteDialog(
    title: String,
    initialName: String,
    initialUrl: String,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var name by remember(title, initialName, initialUrl) { mutableStateOf(initialName) }
    var url by remember(title, initialName, initialUrl) { mutableStateOf(initialUrl) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = Color.White) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("نام سایت") }, colors = fieldColors())
                OutlinedTextField(value = url, onValueChange = { url = it }, singleLine = true, label = { Text("آدرس سایت") }, placeholder = { Text("https://example.com") }, colors = fieldColors())
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name.trim(), url.trim()) }, enabled = name.isNotBlank() && url.contains(".") && !url.contains(" ")) {
                Text("ذخیره", color = Mint)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("انصراف", color = Muted) } },
        containerColor = Panel
    )
}

@Composable
fun Header(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(15.dp)).background(Color(0xFF183748)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Mint)
        }
        Column {
            Text(title, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
            Text(subtitle, color = Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun ScoreCard(score: Int, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("امتیاز سلامت صفحه", color = Muted, fontSize = 11.sp)
            Text("${score} از ۱۰۰", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
            Text("بر اساس بررسی فنی اولیه", color = Muted, fontSize = 10.sp)
        }
    }
}

@Composable
fun MetricCard(label: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(icon, null, tint = Cyan, modifier = Modifier.size(19.dp))
            Text(value, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(label, color = Muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun InfoPanel(title: String, body: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(21.dp))
            Column {
                Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(body, color = Muted, fontSize = 11.sp, lineHeight = 18.sp)
            }
        }
    }
}

@Composable
private fun AuditRow(label: String, value: String, good: Boolean) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(13.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, color = Muted, fontSize = 10.sp)
                Text(value, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(
                if (good) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                null, tint = if (good) Mint else Color(0xFFFFC56B)
            )
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White, unfocusedTextColor = Color.White,
    focusedBorderColor = Mint, unfocusedBorderColor = Color(0xFF40516A),
    focusedLabelColor = Mint, unfocusedLabelColor = Muted,
    cursorColor = Mint, focusedPlaceholderColor = Muted, unfocusedPlaceholderColor = Muted
)

private suspend fun scanSite(raw: String): AuditResult = withContext(Dispatchers.IO) {
    val normalized = cleanUrl(raw)
    val parsed = runCatching { URL(normalized) }.getOrElse {
        throw IllegalArgumentException("آدرس واردشده معتبر نیست. نمونه درست: https://yarag.ir")
    }
    require(parsed.protocol.equals("https", true) || parsed.protocol.equals("http", true)) {
        "فقط نشانی‌های http و https قابل بررسی هستند."
    }
    require(parsed.host.isNotBlank()) { "نام دامنه در آدرس پیدا نشد." }

    val response = try {
        Jsoup.connect(normalized)
            .userAgent("Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "fa-IR,fa;q=0.9,en-US;q=0.8,en;q=0.7")
            .timeout(35000)
            .maxBodySize(5 * 1024 * 1024)
            .followRedirects(true)
            .ignoreHttpErrors(true)
            .ignoreContentType(true)
            .execute()
    } catch (e: java.net.UnknownHostException) {
        throw IllegalStateException("دامنه پیدا نشد (DNS). آدرس سایت و اتصال اینترنت را بررسی کن.")
    } catch (e: javax.net.ssl.SSLException) {
        throw IllegalStateException("اتصال امن SSL سایت برقرار نشد. گواهی HTTPS یا زنجیره SSL هاست را بررسی کن.")
    } catch (e: java.net.SocketTimeoutException) {
        throw IllegalStateException("پاسخ سایت بیش از ۳۵ ثانیه طول کشید (Timeout).")
    } catch (e: java.net.ConnectException) {
        throw IllegalStateException("اتصال به سرور سایت برقرار نشد. فایروال یا وضعیت هاست را بررسی کن.")
    } catch (e: Exception) {
        throw IllegalStateException("دریافت صفحه ناموفق بود: ${e.localizedMessage ?: e.javaClass.simpleName}")
    }

    val status = response.statusCode()
    val finalUrl = response.url().toString()
    if (status !in 200..299) {
        val detail = when (status) {
            401, 403 -> "سرور یا فایروال دسترسی درخواست اپ را رد کرده است. قانون امنیتی/WAF و لاگ هاست را بررسی کن."
            404 -> "صفحه اصلی در این نشانی پیدا نشد."
            429 -> "سرور تعداد درخواست‌ها را محدود کرده است؛ کمی بعد دوباره امتحان کن."
            in 500..599 -> "سرور سایت خطای داخلی برگرداند."
            else -> "سرور پاسخ قابل‌قبولی برنگرداند."
        }
        throw IllegalStateException("خطای HTTP $status: $detail")
    }

    val contentType = response.contentType().orEmpty()
    if (contentType.isNotBlank() && !contentType.contains("html", true) && !contentType.contains("xhtml", true)) {
        throw IllegalStateException("پاسخ سایت صفحه HTML نیست (نوع محتوا: $contentType).")
    }
    val doc = response.parse()
    val title = doc.title().trim()
    val description = doc.selectFirst("meta[name=description]")?.attr("content")?.trim().orEmpty()
    val h1 = doc.selectFirst("h1")?.text()?.trim().orEmpty()
    val visibleText = doc.body()?.text().orEmpty()
    if (title.isBlank() && visibleText.isBlank()) {
        throw IllegalStateException("سرور پاسخ داد، اما محتوای قابل‌خواندن صفحه خالی است؛ ممکن است سایت به JavaScript یا تأیید امنیتی نیاز داشته باشد.")
    }
    val words = visibleText.split(Regex("\\s+")).count(String::isNotBlank)
    val images = doc.select("img").size
    val missingAlt = doc.select("img").count { it.attr("alt").isBlank() }
    val links = doc.select("a[href]").size
    val finalHttps = runCatching { URL(finalUrl).protocol.equals("https", true) }.getOrDefault(false)
    var score = 0
    if (title.isNotBlank()) score += 15
    if (title.length in 30..60) score += 10
    if (description.isNotBlank()) score += 15
    if (description.length in 70..160) score += 10
    if (h1.isNotBlank()) score += 15
    if (words >= 300) score += 15
    if (images == 0 || missingAlt == 0) score += 10
    if (links > 0) score += 5
    if (finalHttps) score += 5
    AuditResult(
        url = finalUrl, title = title, description = description, h1 = h1,
        words = words, images = images, missingAlt = missingAlt, links = links,
        https = finalHttps, score = score.coerceIn(0, 100),
        checkedAt = SimpleDateFormat("yyyy/MM/dd  HH:mm", Locale("fa", "IR")).format(Date())
    )
}
