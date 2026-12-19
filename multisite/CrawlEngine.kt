package ir.yarag.sitetester

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.ArrayDeque

private data class CrawlSeed(val url: String, val hint: String)
private data class CrawlTask(val url: String, val depth: Int, val hint: String)
private data class RobotsRules(val disallow: List<String>, val allow: List<String>, val sitemaps: List<String>)

private data class CrawlPage(
    val url: String, val finalUrl: String, val status: Int, val type: String,
    val title: String, val description: String, val h1: String, val h1Count: Int,
    val canonical: String, val robots: String, val words: Int, val images: Int,
    val missingAlt: Int, val internalLinks: Int, val externalLinks: Int, val issues: List<String>
)

private data class CrawlReport(
    val startUrl: String, val checkedAt: String, val pages: List<CrawlPage>,
    val sitemapCount: Int, val discoveredCount: Int, val robotsDisallowed: Int
) {
    val okCount get() = pages.count { it.status in 200..299 }
    val productCount get() = pages.count { it.type == "محصول" }
    val categoryCount get() = pages.count { it.type == "دسته محصول" }
    val issueCount get() = pages.sumOf { it.issues.size }
    val errorCount get() = pages.count { it.status == 0 || it.status >= 400 }
}

private fun crawlerDate(): String =
    SimpleDateFormat("yyyy/MM/dd  HH:mm", Locale("fa", "IR")).format(Date())

private fun robotsPathAllowed(url: String, rules: RobotsRules): Boolean {
    val path = runCatching { URL(url).path.ifBlank { "/" } }.getOrDefault("/")
    val blocked = rules.disallow.filter { path.startsWith(it) }.maxByOrNull { it.length }
    val allowed = rules.allow.filter { path.startsWith(it) }.maxByOrNull { it.length }
    return blocked == null || (allowed != null && allowed.length >= blocked.length)
}

private fun allowedHostSet(base: String): Set<String> {
    val host = URL(base).host.lowercase(Locale.ROOT).removePrefix("www.")
    return setOf(host, "www.$host")
}

private fun readRobots(base: String): RobotsRules {
    val disallow = mutableListOf<String>()
    val allow = mutableListOf<String>()
    val sitemaps = mutableListOf<String>()
    try {
        val response = Jsoup.connect(URL(URL(base), "/robots.txt").toString())
            .userAgent("YaragSiteTester/3.3.0 (+site audit)")
            .timeout(9000).maxBodySize(256 * 1024).ignoreHttpErrors(true).execute()
        if (response.statusCode() !in 200..299) return RobotsRules(emptyList(), emptyList(), emptyList())
        var agents = mutableListOf<String>()
        var groupHasDirectives = false
        var appliesToOurAgent = false
        response.body().lineSequence().forEach { raw ->
            val line = raw.substringBefore("#").trim()
            if (line.isBlank()) return@forEach
            val split = line.split(":", limit = 2)
            if (split.size != 2) return@forEach
            val key = split[0].trim().lowercase(Locale.ROOT)
            val value = split[1].trim()
            when (key) {
                "user-agent" -> {
                    if (groupHasDirectives) {
                        agents = mutableListOf()
                        groupHasDirectives = false
                        appliesToOurAgent = false
                    }
                    agents.add(value.lowercase(Locale.ROOT))
                    appliesToOurAgent = agents.any { it == "*" || it.contains("yaragsitetester") }
                }
                "disallow" -> {
                    groupHasDirectives = true
                    if (appliesToOurAgent && value.isNotBlank()) disallow.add(value.removeSuffix("$").removeSuffix("*"))
                }
                "allow" -> {
                    groupHasDirectives = true
                    if (appliesToOurAgent && value.isNotBlank()) allow.add(value.removeSuffix("$").removeSuffix("*"))
                }
                "sitemap" -> sitemaps.add(value)
            }
        }
    } catch (_: Exception) {
        // robots.txt may be absent or blocked; conventional sitemaps and public links are still tried.
    }
    return RobotsRules(disallow.distinct(), allow.distinct(), sitemaps.distinct())
}

private fun sitemapHint(sitemapUrl: String): String {
    val file = runCatching { URL(sitemapUrl).path.substringAfterLast('/').lowercase(Locale.ROOT) }.getOrDefault("")
    return when {
        file.contains("product_cat") || file.contains("product-category") -> "دسته محصول"
        file.contains("product") -> "محصول"
        file.contains("category") -> "دسته"
        file.contains("post") -> "نوشته"
        else -> ""
    }
}

private fun normalizedInternalUrl(base: String, candidate: String, allowedHosts: Set<String>): String? {
    return try {
        val value = candidate.trim()
        if (value.isBlank() || value.startsWith("#") || value.startsWith("mailto:", true) ||
            value.startsWith("tel:", true) || value.startsWith("javascript:", true) || value.startsWith("data:", true)) return null
        val resolved = URI(base).resolve(value).normalize()
        val scheme = resolved.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = resolved.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
        if (host !in allowedHosts) return null
        val path = resolved.rawPath?.ifBlank { "/" } ?: "/"
        val lowerPath = path.lowercase(Locale.ROOT)
        val ignored = listOf(".jpg", ".jpeg", ".png", ".gif", ".webp", ".svg", ".pdf", ".zip",
            ".mp4", ".mp3", ".css", ".js", ".xml", ".json", ".woff", ".woff2")
        if (ignored.any { lowerPath.endsWith(it) }) return null
        val port = if (resolved.port >= 0) ":${resolved.port}" else ""
        "$scheme://$host$port$path".trimEnd('/').let {
            if (it.substringAfter("://").substringAfter('/', "").isBlank()) "$it/" else it
        }
    } catch (_: Exception) { null }
}

private fun classifyCrawlPage(url: String, doc: org.jsoup.nodes.Document, hint: String): String {
    if (hint in listOf("محصول", "دسته محصول", "دسته", "نوشته")) return if (hint == "دسته") "دسته‌بندی" else hint
    val path = runCatching { URL(url).path.lowercase(Locale.ROOT) }.getOrDefault("")
    if (path.contains("/product-category/") || path.contains("/product_cat/")) return "دسته محصول"
    if (path.contains("/category/")) return "دسته‌بندی"
    val structured = doc.select("script[type=application/ld+json]").joinToString(" ") { it.data() + it.html() }
    val productJson = Regex("\"@type\"\\s*:\\s*(\"Product\"|\\[.*?\"Product\")", RegexOption.IGNORE_CASE).containsMatchIn(structured)
    if (productJson || doc.selectFirst("meta[property=og:type]")?.attr("content")?.contains("product", true) == true) return "محصول"
    if (path.contains("/product/")) return "محصول"
    if (path.contains("/tag/") || path.contains("/product-tag/")) return "برچسب"
    if (path.contains("/blog/") || path.contains("/news/") || path.contains("/article/")) return "نوشته"
    return "صفحه"
}

private fun loadSitemapSeeds(base: String, robots: RobotsRules, maxUrls: Int): Pair<List<CrawlSeed>, Int> {
    val sitemapQueue = ArrayDeque<String>()
    robots.sitemaps.forEach(sitemapQueue::addLast)
    listOf("/sitemap_index.xml", "/sitemap.xml", "/wp-sitemap.xml").forEach { sitemapQueue.addLast(URL(URL(base), it).toString()) }
    val seenSitemaps = linkedSetOf<String>()
    val seeds = linkedMapOf<String, CrawlSeed>()
    while (sitemapQueue.isNotEmpty() && seenSitemaps.size < 12 && seeds.size < maxUrls * 5) {
        val sitemapUrl = sitemapQueue.removeFirst()
        if (!seenSitemaps.add(sitemapUrl)) continue
        try {
            val response = Jsoup.connect(sitemapUrl)
                .userAgent("YaragSiteTester/3.3.0 (+site audit)")
                .header("Accept", "application/xml,text/xml,*/*")
                .timeout(10000).maxBodySize(3 * 1024 * 1024).followRedirects(true)
                .ignoreHttpErrors(true).ignoreContentType(true).execute()
            if (response.statusCode() !in 200..299 || response.body().isBlank()) continue
            val xml = Jsoup.parse(response.body(), "", Parser.xmlParser())
            val hint = sitemapHint(sitemapUrl)
            val isIndex = xml.selectFirst("sitemapindex") != null || xml.select("sitemap > loc").isNotEmpty()
            if (isIndex) {
                xml.select("sitemap > loc, sitemapindex loc").forEach { element ->
                    val child = element.text().trim()
                    if (child.startsWith("http", true) && sitemapQueue.size < 30) sitemapQueue.addLast(child)
                }
            } else {
                xml.select("url > loc, urlset > url > loc, loc").forEach { element ->
                    val normalized = normalizedInternalUrl(base, element.text().trim(), allowedHostSet(base))
                    if (normalized != null && seeds.size < maxUrls * 5) {
                        val old = seeds[normalized]
                        seeds[normalized] = CrawlSeed(normalized, old?.hint?.takeIf(String::isNotBlank) ?: hint)
                    }
                }
            }
        } catch (_: Exception) {
            // Continue with the remaining sitemap candidates.
        }
    }
    return seeds.values.toList() to seenSitemaps.size
}

private fun pageIssues(page: CrawlPage): List<String> {
    val issues = mutableListOf<String>()
    if (page.status == 0) issues.add("دریافت صفحه ناموفق بود")
    else if (page.status !in 200..299) issues.add("خطای HTTP ${page.status}")
    if (page.title.isBlank()) issues.add("عنوان SEO ندارد")
    else if (page.title.length < 20 || page.title.length > 65) issues.add("طول عنوان نیاز به بازبینی دارد")
    if (page.description.isBlank()) issues.add("توضیحات متا ندارد")
    else if (page.description.length < 60 || page.description.length > 170) issues.add("طول توضیحات متا نیاز به بازبینی دارد")
    if (page.h1.isBlank()) issues.add("تیتر H1 ندارد")
    if (page.h1Count > 1) issues.add("بیش از یک H1 دارد")
    if (page.missingAlt > 0) issues.add("${page.missingAlt} تصویر بدون alt")
    if (page.words < 80) issues.add("محتوای متنی بسیار کم")
    if (page.robots.contains("noindex", true)) issues.add("noindex فعال است")
    if (page.finalUrl != page.url) issues.add("تغییر مسیر به نشانی نهایی")
    return issues
}

private suspend fun crawlWebsite(
    rawUrl: String, maxPages: Int, onProgress: suspend (Int, Int, String) -> Unit
): CrawlReport = withContext(Dispatchers.IO) {
    val input = runCatching { URL(if (rawUrl.startsWith("http", true)) rawUrl else "https://$rawUrl") }
        .getOrElse { throw IllegalArgumentException("آدرس سایت معتبر نیست.") }
    require(input.protocol == "http" || input.protocol == "https") { "فقط نشانی http یا https پذیرفته می‌شود." }
    val base = "${input.protocol}://${input.authority}/"
    val hosts = allowedHostSet(base)
    val robots = readRobots(base)
    val sitemapResult = loadSitemapSeeds(base, robots, maxPages)
    val seeds = linkedMapOf<String, CrawlSeed>()
    sitemapResult.first.forEach { seeds[it.url] = it }
    val home = normalizedInternalUrl(base, base, hosts) ?: base
    seeds.putIfAbsent(home, CrawlSeed(home, ""))

    val queue = ArrayDeque<CrawlTask>()
    queue.addLast(CrawlTask(home, 0, ""))
    seeds.values.filter { it.url != home }.forEach { queue.addLast(CrawlTask(it.url, 0, it.hint)) }
    val queued = seeds.keys.toMutableSet()
    val visited = linkedSetOf<String>()
    val pages = mutableListOf<CrawlPage>()
    var robotsSkipped = 0

    while (queue.isNotEmpty() && pages.size < maxPages) {
        val task = queue.removeFirst()
        if (!visited.add(task.url)) continue
        if (!robotsPathAllowed(task.url, robots)) {
            robotsSkipped++
            pages.add(CrawlPage(task.url, task.url, 0, task.hint.ifBlank { "صفحه" }, "", "", "", 0,
                "", "robots.txt", 0, 0, 0, 0, 0, listOf("مسیر توسط robots.txt مسدود شده؛ بررسی نشد")))
            onProgress(pages.size, maxPages, "مسیر طبق robots.txt بررسی نشد")
            continue
        }
        onProgress(pages.size, maxPages, task.url)
        try {
            val response = Jsoup.connect(task.url)
                .userAgent("Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36 YaragSiteTester/3.3.0")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "fa-IR,fa;q=0.9,en-US;q=0.8,en;q=0.7")
                .timeout(14000).maxBodySize(2 * 1024 * 1024).followRedirects(true)
                .ignoreHttpErrors(true).ignoreContentType(true).execute()
            val status = response.statusCode()
            val finalUrl = response.url().toString()
            val contentType = response.contentType().orEmpty()
            val doc = if (status in 200..299 && (contentType.isBlank() || contentType.contains("html", true) || contentType.contains("xhtml", true))) response.parse() else null
            if (doc == null) {
                val reason = when {
                    status == 403 -> "دسترسی توسط سرور یا WAF رد شد"
                    status == 404 -> "صفحه پیدا نشد"
                    status == 429 -> "محدودیت تعداد درخواست‌ها"
                    status >= 500 -> "خطای سمت سرور"
                    status == 0 -> "پاسخ HTTP دریافت نشد"
                    !contentType.contains("html", true) -> "پاسخ صفحه HTML نیست"
                    else -> "صفحه قابل تجزیه نیست"
                }
                pages.add(CrawlPage(task.url, finalUrl, status, task.hint.ifBlank { "صفحه" }, "", "", "", 0,
                    "", "", 0, 0, 0, 0, 0, listOf(reason)))
            } else {
                val title = doc.title().trim()
                val description = doc.selectFirst("meta[name=description]")?.attr("content")?.trim().orEmpty()
                val h1Elements = doc.select("h1")
                val h1 = h1Elements.firstOrNull()?.text()?.trim().orEmpty()
                val canonicalRaw = doc.selectFirst("link[rel=canonical]")?.attr("href").orEmpty()
                val canonical = if (canonicalRaw.isBlank()) "" else runCatching { URI(finalUrl).resolve(canonicalRaw).toString() }.getOrDefault(canonicalRaw)
                val robotsMeta = doc.select("meta[name=robots], meta[name=googlebot]").joinToString(" ") { it.attr("content") }.trim()
                val words = doc.body()?.text()?.split(Regex("\\s+"))?.count(String::isNotBlank) ?: 0
                val images = doc.select("img").size
                val missingAlt = doc.select("img").count { it.attr("alt").isBlank() }
                val allLinks = doc.select("a[href]")
                val pageHost = runCatching { URL(finalUrl).host.lowercase(Locale.ROOT).removePrefix("www.") }.getOrDefault("")
                val internalLinks = allLinks.count { anchor ->
                    runCatching { URI(finalUrl).resolve(anchor.attr("href")).host?.lowercase(Locale.ROOT)?.removePrefix("www.") == pageHost }.getOrDefault(false)
                }
                val externalLinks = allLinks.size - internalLinks
                val type = classifyCrawlPage(finalUrl, doc, task.hint)
                if (task.depth < 2) {
                    allLinks.forEach { anchor ->
                        val next = normalizedInternalUrl(finalUrl, anchor.attr("href"), hosts) ?: return@forEach
                        if (!robotsPathAllowed(next, robots)) return@forEach
                        if (next !in queued && queue.size + pages.size < maxPages * 4) {
                            queued.add(next)
                            queue.addLast(CrawlTask(next, task.depth + 1, ""))
                        }
                    }
                }
                val page = CrawlPage(task.url, finalUrl, status, type, title, description, h1, h1Elements.size,
                    canonical, robotsMeta, words, images, missingAlt, internalLinks, externalLinks, emptyList())
                pages.add(page.copy(issues = pageIssues(page)))
            }
        } catch (e: Exception) {
            val msg = when (e) {
                is java.net.UnknownHostException -> "خطای DNS: دامنه پیدا نشد"
                is javax.net.ssl.SSLException -> "خطای SSL: اتصال امن برقرار نشد"
                is java.net.SocketTimeoutException -> "پاسخ سرور بیش از زمان مجاز طول کشید"
                is java.net.ConnectException -> "اتصال به سرور برقرار نشد"
                else -> "خطای دریافت: " + (e.localizedMessage ?: e.javaClass.simpleName)
            }
            pages.add(CrawlPage(task.url, task.url, 0, task.hint.ifBlank { "صفحه" }, "", "", "", 0,
                "", "", 0, 0, 0, 0, 0, listOf(msg)))
        }
        if (pages.size < maxPages && queue.isNotEmpty()) delay(250)
    }

    val titleGroups = pages.filter { it.title.isNotBlank() }.groupBy { it.title.trim().lowercase(Locale.ROOT) }.filterValues { it.size > 1 }
    val descriptionGroups = pages.filter { it.description.isNotBlank() }.groupBy { it.description.trim().lowercase(Locale.ROOT) }.filterValues { it.size > 1 }
    val enriched = pages.map { page ->
        val extra = mutableListOf<String>()
        if (page.title.isNotBlank()) titleGroups[page.title.trim().lowercase(Locale.ROOT)]?.let { extra.add("عنوان تکراری در ${it.size} صفحه") }
        if (page.description.isNotBlank()) descriptionGroups[page.description.trim().lowercase(Locale.ROOT)]?.let { extra.add("توضیحات متای تکراری") }
        page.copy(issues = (page.issues + extra).distinct())
    }
    CrawlReport(base, crawlerDate(), enriched, sitemapResult.second, queued.size, robotsSkipped)
}

private fun reportToJson(report: CrawlReport): String {
    val rows = JSONArray()
    report.pages.forEach { p ->
        rows.put(JSONObject().put("url", p.url).put("finalUrl", p.finalUrl).put("status", p.status)
            .put("type", p.type).put("title", p.title).put("description", p.description)
            .put("h1", p.h1).put("h1Count", p.h1Count).put("canonical", p.canonical)
            .put("robots", p.robots).put("words", p.words).put("images", p.images)
            .put("missingAlt", p.missingAlt).put("internalLinks", p.internalLinks)
            .put("externalLinks", p.externalLinks).put("issues", JSONArray(p.issues)))
    }
    return JSONObject().put("startUrl", report.startUrl).put("checkedAt", report.checkedAt)
        .put("sitemapCount", report.sitemapCount).put("discoveredCount", report.discoveredCount)
        .put("robotsDisallowed", report.robotsDisallowed).put("pages", rows).toString()
}

private fun reportFromJson(raw: String?): CrawlReport? {
    if (raw.isNullOrBlank()) return null
    return try {
        val root = JSONObject(raw)
        val rows = root.optJSONArray("pages") ?: JSONArray()
        val pages = (0 until rows.length()).mapNotNull { i ->
            val p = rows.optJSONObject(i) ?: return@mapNotNull null
            val issues = p.optJSONArray("issues") ?: JSONArray()
            CrawlPage(p.optString("url"), p.optString("finalUrl"), p.optInt("status"), p.optString("type"),
                p.optString("title"), p.optString("description"), p.optString("h1"), p.optInt("h1Count"),
                p.optString("canonical"), p.optString("robots"), p.optInt("words"), p.optInt("images"),
                p.optInt("missingAlt"), p.optInt("internalLinks"), p.optInt("externalLinks"),
                (0 until issues.length()).map { issues.optString(it) })
        }
        CrawlReport(root.optString("startUrl"), root.optString("checkedAt"), pages, root.optInt("sitemapCount"),
            root.optInt("discoveredCount"), root.optInt("robotsDisallowed"))
    } catch (_: Exception) { null }
}

@Composable
fun CrawlScreen(siteId: String, siteName: String, siteUrl: String) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("yarag_seo", Context.MODE_PRIVATE) }
    var report by remember(siteId) { mutableStateOf(reportFromJson(prefs.getString("crawler_current_$siteId", null))) }
    var previousReport by remember(siteId) { mutableStateOf(reportFromJson(prefs.getString("crawler_previous_$siteId", null))) }
    var busy by remember(siteId) { mutableStateOf(false) }
    var error by remember(siteId) { mutableStateOf("") }
    var progressText by remember(siteId) { mutableStateOf("") }
    var maxPages by remember(siteId) { mutableIntStateOf(80) }
    var filter by remember(siteId) { mutableStateOf("همه") }
    val scope = rememberCoroutineScope()

    PageFrame {
        Header("خزش فروشگاه $siteName", "بررسی محصولات، دسته‌ها و صفحات واقعی سایت", Icons.Rounded.Radar)
        InfoPanel("خزنده واقعی چندصفحه‌ای",
            "ابتدا robots.txt و Sitemap را می‌خواند، سپس صفحات عمومی همان دامنه را با رعایت محدودیت‌های robots.txt بررسی می‌کند. هیچ کلیک یا بازدید ساختگی تولید نمی‌شود.",
            Icons.Rounded.Info, Cyan)
        Text("حداکثر تعداد صفحه در هر اجرا", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(50, 80, 120, 150).forEach { limit ->
                FilterChip(selected = maxPages == limit, onClick = { maxPages = limit }, label = { Text("$limit صفحه") })
            }
        }
        Button(onClick = {
            busy = true
            error = ""
            progressText = "در حال خواندن نقشه سایت و robots.txt..."
            scope.launch {
                try {
                    val old = report
                    val fresh = crawlWebsite(siteUrl, maxPages) { done, total, current ->
                        withContext(Dispatchers.Main) { progressText = "بررسی $done از حداکثر $total صفحه\n${current.take(95)}" }
                    }
                    previousReport = old
                    report = fresh
                    prefs.edit().putString("crawler_previous_$siteId", old?.let(::reportToJson))
                        .putString("crawler_current_$siteId", reportToJson(fresh)).apply()
                    progressText = "بررسی تمام شد."
                } catch (e: Exception) {
                    error = e.localizedMessage ?: "خزش سایت انجام نشد."
                } finally { busy = false }
            }
        }, enabled = !busy && siteUrl.isNotBlank(), modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(15.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Color(0xFF0A1020))) {
            if (busy) CircularProgressIndicator(Modifier.size(19.dp), color = Color(0xFF0A1020), strokeWidth = 2.dp)
            else Icon(Icons.Rounded.PlayArrow, null)
            Spacer(Modifier.width(8.dp))
            Text(if (busy) "در حال بررسی صفحات..." else "شروع خزش کامل سایت", fontWeight = FontWeight.Bold)
        }
        if (busy) InfoPanel("پیشرفت خزش", progressText, Icons.Rounded.Sync, Cyan)
        if (error.isNotBlank()) InfoPanel("خزش کامل نشد", error, Icons.Rounded.ErrorOutline, Color(0xFFFF9C9C))

        val current = report
        if (current != null) {
            Text("گزارش ${current.checkedAt}", color = Muted, fontSize = 11.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCard("صفحات بررسی‌شده", current.pages.size.toString(), Icons.Rounded.Language, Modifier.weight(1f))
                MetricCard("محصولات", current.productCount.toString(), Icons.Rounded.Inventory2, Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCard("دسته‌های محصول", current.categoryCount.toString(), Icons.Rounded.Category, Modifier.weight(1f))
                MetricCard("دارای ایراد", current.pages.count { it.issues.isNotEmpty() }.toString(), Icons.Rounded.WarningAmber, Modifier.weight(1f))
            }
            InfoPanel("خلاصه کشف صفحات",
                "سایت‌مپ‌های خوانده‌شده: ${current.sitemapCount}  •  نشانی‌های کشف‌شده: ${current.discoveredCount}  •  پاسخ موفق: ${current.okCount}  •  خطا/محدودیت HTTP: ${current.errorCount}  •  مسیرهای ردشده توسط robots.txt: ${current.robotsDisallowed}  •  مجموع موارد قابل‌اقدام: ${current.issueCount}",
                Icons.Rounded.Assessment, Mint)
            previousReport?.let { old ->
                val oldByUrl = old.pages.associateBy { it.url }
                val newByUrl = current.pages.associateBy { it.url }
                val added = newByUrl.keys.count { it !in oldByUrl }
                val removed = oldByUrl.keys.count { it !in newByUrl }
                val changed = newByUrl.keys.intersect(oldByUrl.keys).count { url ->
                    val a = oldByUrl[url]!!
                    val b = newByUrl[url]!!
                    a.status != b.status || a.title != b.title || a.description != b.description ||
                        a.h1 != b.h1 || a.canonical != b.canonical || a.issues != b.issues
                }
                InfoPanel("مقایسه با بررسی قبلی", "صفحات تازه: $added  •  در بررسی قبلی بودند ولی این بار پیدا نشدند: $removed  •  تغییرکرده: $changed", Icons.Rounded.CompareArrows, Cyan)
            }
            OutlinedButton(onClick = {
                val text = buildString {
                    appendLine("گزارش خزش Yarag SEO Studio")
                    appendLine("سایت: ${current.startUrl}")
                    appendLine("زمان: ${current.checkedAt}")
                    appendLine("صفحات: ${current.pages.size} | محصولات: ${current.productCount} | دسته محصولات: ${current.categoryCount}")
                    appendLine("صفحات دارای ایراد: ${current.pages.count { it.issues.isNotEmpty() }} | کل موارد: ${current.issueCount}")
                    current.pages.filter { it.issues.isNotEmpty() }.take(100).forEach { page ->
                        appendLine()
                        appendLine("${page.type} | HTTP ${page.status} | ${page.url}")
                        appendLine("عنوان: ${page.title}")
                        page.issues.forEach { appendLine("- $it") }
                    }
                }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "گزارش خزش $siteName")
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                context.startActivity(Intent.createChooser(send, "اشتراک گزارش خزش"))
            }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Share, null)
                Spacer(Modifier.width(7.dp))
                Text("اشتراک گزارش")
            }
            Text("فیلتر صفحات", color = Color.White, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                listOf("همه", "دارای ایراد", "محصول", "دسته محصول").forEach { option ->
                    FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option) })
                }
            }
            val shown = current.pages.filter { page ->
                when (filter) {
                    "دارای ایراد" -> page.issues.isNotEmpty()
                    "محصول" -> page.type == "محصول"
                    "دسته محصول" -> page.type == "دسته محصول"
                    else -> true
                }
            }
            Text("${shown.size} صفحه در این فیلتر", color = Muted, fontSize = 11.sp)
            shown.take(150).forEach { page ->
                Card(modifier = Modifier.fillMaxWidth().clickable {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page.finalUrl.ifBlank { page.url }))) }
                }, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(15.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(page.type, color = Mint, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            Spacer(Modifier.weight(1f))
                            Text(if (page.status == 0) "بدون پاسخ" else "HTTP ${page.status}",
                                color = if (page.status in 200..299) Cyan else Color(0xFFFFC56B), fontSize = 10.sp)
                        }
                        Text(page.title.ifBlank { "عنوان صفحه پیدا نشد" }, color = Color.White, fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(page.url, color = Muted, fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${page.words} کلمه • ${page.images} تصویر • ${page.internalLinks} لینک داخلی • ${page.externalLinks} لینک خارجی",
                            color = Muted, fontSize = 10.sp)
                        if (page.issues.isNotEmpty()) Text(page.issues.joinToString("  •  "), color = Color(0xFFFFC56B), fontSize = 10.sp, lineHeight = 16.sp)
                        else Text("مشکل پایه‌ای در موارد بررسی‌شده پیدا نشد", color = Mint, fontSize = 10.sp)
                    }
                }
            }
            if (shown.isEmpty()) InfoPanel("نتیجه‌ای در این فیلتر نیست", "فیلتر دیگری را انتخاب کن یا خزش تازه انجام بده.", Icons.Rounded.Info, Cyan)
            Text("با لمس هر ردیف، همان صفحه در مرورگر باز می‌شود. تحلیل محتوا فقط بر اساس HTML دریافتی است؛ صفحات کاملاً JavaScript-rendered ممکن است به خزنده مرورگری پیشرفته‌تری نیاز داشته باشند.",
                color = Muted, fontSize = 10.sp, lineHeight = 16.sp)
        } else {
            InfoPanel("هنوز خزش اجرا نشده",
                "با شروع خزش، برنامه سایت‌مپ، محصولات، دسته‌ها، صفحات داخلی، خطاهای HTTP و مشکلات پایه SEO را ثبت می‌کند. گزارش روی همین گوشی ذخیره می‌شود.",
                Icons.Rounded.Search, Cyan)
        }
    }
}
