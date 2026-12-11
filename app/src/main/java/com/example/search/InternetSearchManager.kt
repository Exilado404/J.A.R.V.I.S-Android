package com.example.search

import com.example.data.local.entity.SearchProviderType
import com.example.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class SearchResultItem(
    val title: String,
    val url: String,
    val snippet: String,
    val source: String,
)

data class InternetSearchResponse(
    val success: Boolean,
    val providerUsed: SearchProviderType,
    val query: String,
    val results: List<SearchResultItem> = emptyList(),
    val errorMessage: String? = null,
)

data class FetchedWebPage(
    val success: Boolean,
    val url: String,
    val statusCode: Int?,
    val title: String?,
    val textContent: String,
    val truncated: Boolean = false,
    val errorMessage: String? = null,
)

class SsrfBlockedException(message: String) : SecurityException(message)

class InternetSearchManager(
    private val settingsRepository: SettingsRepository,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
    private val dnsResolver: (String) -> List<InetAddress> = { host ->
        InetAddress.getAllByName(host).toList()
    },
) {
    suspend fun search(
        query: String,
        maxResults: Int = 6,
    ): InternetSearchResponse = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext InternetSearchResponse(
                success = false,
                providerUsed = SearchProviderType.DUCKDUCKGO,
                query = cleanQuery,
                errorMessage = "A consulta de busca está vazia.",
            )
        }

        val settings = settingsRepository.getSettings()
        if (!settings.allowInternetSearch) {
            return@withContext InternetSearchResponse(
                success = false,
                providerUsed = settings.searchProvider,
                query = cleanQuery,
                errorMessage = "Busca na internet desativada nas Configurações.",
            )
        }

        when (settings.searchProvider) {
            SearchProviderType.SEARXNG -> searchSearxng(
                baseUrl = settings.searxngBaseUrl,
                query = cleanQuery,
                maxResults = maxResults.coerceIn(1, 15),
            )
            SearchProviderType.DUCKDUCKGO -> searchDuckDuckGo(
                query = cleanQuery,
                maxResults = maxResults.coerceIn(1, 15),
            )
        }
    }

    suspend fun openUrl(rawUrl: String, maxChars: Int = 12_000): FetchedWebPage = withContext(Dispatchers.IO) {
        val settings = settingsRepository.getSettings()
        if (!settings.allowInternetSearch) {
            return@withContext FetchedWebPage(
                success = false,
                url = rawUrl,
                statusCode = null,
                title = null,
                textContent = "",
                errorMessage = "Acesso externo à internet está desativado nas Configurações.",
            )
        }

        val initialUrl = rawUrl.trim().toHttpUrlOrNull()
        if (initialUrl == null || (initialUrl.scheme != "https" && initialUrl.scheme != "http")) {
            return@withContext FetchedWebPage(
                success = false,
                url = rawUrl,
                statusCode = null,
                title = null,
                textContent = "",
                errorMessage = "URL inválida ou esquema não suportado (apenas HTTP/HTTPS).",
            )
        }

        try {
            var currentUrl: HttpUrl = initialUrl
            var hops = 0
            while (true) {
                val pinnedAddrs = validatePublicHttpUrlAndResolve(currentUrl)
                val pinnedClient = buildPinnedSafeClient(currentUrl.host, pinnedAddrs)
                val req = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", USER_AGENT)
                    .get()
                    .build()

                val outcome = pinnedClient.newCall(req).execute().use { resp ->
                    if (resp.code in 300..399) {
                        val location = resp.header("Location")
                        if (location.isNullOrBlank()) {
                            return@use RedirectOrPage.Page(
                                FetchedWebPage(
                                    success = false,
                                    url = currentUrl.toString(),
                                    statusCode = resp.code,
                                    title = null,
                                    textContent = "",
                                    errorMessage = "Redirecionamento HTTP ${resp.code} sem cabeçalho Location.",
                                ),
                            )
                        }
                        val nextUrl = currentUrl.resolve(location)
                            ?: return@use RedirectOrPage.Page(
                                FetchedWebPage(
                                    success = false,
                                    url = currentUrl.toString(),
                                    statusCode = resp.code,
                                    title = null,
                                    textContent = "",
                                    errorMessage = "Redirecionamento para URL inválida bloqueado.",
                                ),
                            )
                        return@use RedirectOrPage.Redirect(nextUrl)
                    }

                    val code = resp.code
                    if (!resp.isSuccessful) {
                        return@use RedirectOrPage.Page(
                            FetchedWebPage(
                                success = false,
                                url = currentUrl.toString(),
                                statusCode = code,
                                title = null,
                                textContent = "",
                                errorMessage = "Erro HTTP $code ao acessar ${currentUrl.host}.",
                            ),
                        )
                    }

                    val (rawBody, byteTruncated) = readBoundedUtf8(resp.body, MAX_WEB_BODY_BYTES)
                    val title = extractHtmlTitle(rawBody)
                    val cleanText = stripHtmlToPlainText(rawBody)
                    val truncated = byteTruncated || cleanText.length > maxChars
                    RedirectOrPage.Page(
                        FetchedWebPage(
                            success = true,
                            url = currentUrl.toString(),
                            statusCode = code,
                            title = title,
                            textContent = cleanText.take(maxChars),
                            truncated = truncated,
                        ),
                    )
                }

                when (outcome) {
                    is RedirectOrPage.Page -> return@withContext outcome.page
                    is RedirectOrPage.Redirect -> {
                        hops += 1
                        if (hops > MAX_REDIRECT_HOPS) {
                            return@withContext FetchedWebPage(
                                success = false,
                                url = outcome.nextUrl.toString(),
                                statusCode = null,
                                title = null,
                                textContent = "",
                                errorMessage = "Muitos redirecionamentos (máximo $MAX_REDIRECT_HOPS).",
                            )
                        }
                        currentUrl = outcome.nextUrl
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        } catch (ce: CancellationException) {
            throw ce
        } catch (ssrf: SsrfBlockedException) {
            FetchedWebPage(
                success = false,
                url = rawUrl,
                statusCode = null,
                title = null,
                textContent = "",
                errorMessage = ssrf.message ?: "Destino bloqueado pela proteção anti-SSRF.",
            )
        } catch (_: UnknownHostException) {
            FetchedWebPage(
                success = false,
                url = rawUrl,
                statusCode = null,
                title = null,
                textContent = "",
                errorMessage = "Sem conexão ou falha DNS ao resolver ${initialUrl.host}.",
            )
        } catch (_: SocketTimeoutException) {
            FetchedWebPage(
                success = false,
                url = rawUrl,
                statusCode = null,
                title = null,
                textContent = "",
                errorMessage = "Tempo esgotado ao carregar ${initialUrl.host}.",
            )
        } catch (t: Throwable) {
            FetchedWebPage(
                success = false,
                url = rawUrl,
                statusCode = null,
                title = null,
                textContent = "",
                errorMessage = "Erro de rede: ${t.message ?: t::class.java.simpleName}",
            )
        }
    }

    internal fun validatePublicHttpUrlAndResolve(url: HttpUrl): List<InetAddress> {
        if (url.scheme != "https" && url.scheme != "http") {
            throw SsrfBlockedException("Esquema não permitido (${url.scheme}). Apenas HTTP/HTTPS públicos são aceitos.")
        }
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) {
            throw SsrfBlockedException("Credenciais embutidas na URL são bloqueadas por segurança.")
        }
        val host = url.host.trim().lowercase()
        if (host.isBlank() || host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) {
            throw SsrfBlockedException("Host local/interno bloqueado pela política anti-SSRF ($host).")
        }
        val resolved = try {
            dnsResolver(host)
        } catch (e: UnknownHostException) {
            throw e
        } catch (t: Throwable) {
            throw UnknownHostException("Falha DNS em $host: ${t.message}")
        }
        if (resolved.isEmpty()) {
            throw UnknownHostException("Nenhum endereço retornado pelo DNS para $host")
        }
        resolved.forEach { addr ->
            if (!isPublicRoamableAddress(addr)) {
                throw SsrfBlockedException(
                    "Acesso bloqueado: '$host' resolve para endereço privado, loopback ou reservado (${addr.hostAddress}).",
                )
            }
        }
        return resolved
    }

    private fun buildPinnedSafeClient(expectedHost: String, pinnedAddrs: List<InetAddress>): OkHttpClient {
        val safeDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                return if (hostname.equals(expectedHost, ignoreCase = true)) {
                    pinnedAddrs
                } else {
                    val extra = dnsResolver(hostname)
                    extra.forEach { addr ->
                        if (!isPublicRoamableAddress(addr)) {
                            throw SsrfBlockedException("DNS rebinding bloqueado para $hostname (${addr.hostAddress}).")
                        }
                    }
                    extra
                }
            }
        }
        return client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(safeDns)
            .build()
    }

    private fun readBoundedUtf8(body: ResponseBody?, maxBytes: Int): Pair<String, Boolean> {
        if (body == null) return "" to false
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var truncated = false
        body.byteStream().use { input ->
            while (out.size() < maxBytes) {
                val toRead = minOf(buf.size, maxBytes - out.size() + 1)
                val n = input.read(buf, 0, toRead)
                if (n < 0) break
                val allowed = minOf(n, maxBytes - out.size())
                if (allowed > 0) out.write(buf, 0, allowed)
                if (n > allowed || out.size() >= maxBytes) {
                    val peek = if (n > allowed) 1 else input.read()
                    if (peek >= 0) truncated = true
                    break
                }
            }
        }
        return out.toString(Charsets.UTF_8.name()) to truncated
    }

    private fun searchSearxng(
        baseUrl: String,
        query: String,
        maxResults: Int,
    ): InternetSearchResponse {
        val parsedBase = baseUrl.trim().toHttpUrlOrNull()
        if (parsedBase == null) {
            return InternetSearchResponse(
                success = false,
                providerUsed = SearchProviderType.SEARXNG,
                query = query,
                errorMessage = "URL da instância SearXNG não configurada ou inválida.",
            )
        }
        val searchUrl = parsedBase.newBuilder()
            .addPathSegment("search")
            .addQueryParameter("q", query)
            .addQueryParameter("format", "json")
            .build()

        return try {
            val pinned = validatePublicHttpUrlAndResolve(searchUrl)
            val safeClient = buildPinnedSafeClient(searchUrl.host, pinned)
            val req = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()
            safeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return InternetSearchResponse(
                        success = false,
                        providerUsed = SearchProviderType.SEARXNG,
                        query = query,
                        errorMessage = "SearXNG retornou HTTP ${resp.code}.",
                    )
                }
                val (raw, _) = readBoundedUtf8(resp.body, MAX_WEB_BODY_BYTES)
                val json = JSONObject(raw)
                val arr = json.optJSONArray("results")
                val list = mutableListOf<SearchResultItem>()
                if (arr != null) {
                    for (i in 0 until minOf(arr.length(), maxResults)) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val url = obj.optString("url")
                        val title = obj.optString("title")
                        val content = obj.optString("content")
                        if (url.isNotBlank() && title.isNotBlank()) {
                            list.add(
                                SearchResultItem(
                                    title = decodeHtmlEntities(title),
                                    url = url,
                                    snippet = decodeHtmlEntities(content),
                                    source = parsedBase.host,
                                ),
                            )
                        }
                    }
                }
                InternetSearchResponse(
                    success = true,
                    providerUsed = SearchProviderType.SEARXNG,
                    query = query,
                    results = list,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ssrf: SsrfBlockedException) {
            InternetSearchResponse(
                success = false,
                providerUsed = SearchProviderType.SEARXNG,
                query = query,
                errorMessage = ssrf.message ?: "Instância SearXNG bloqueada pela política anti-SSRF.",
            )
        } catch (t: Throwable) {
            InternetSearchResponse(
                success = false,
                providerUsed = SearchProviderType.SEARXNG,
                query = query,
                errorMessage = "Falha na consulta SearXNG: ${t.message ?: t::class.java.simpleName}",
            )
        }
    }

    private fun searchDuckDuckGo(
        query: String,
        maxResults: Int,
    ): InternetSearchResponse {
        val htmlUrl = "https://html.duckduckgo.com/html/".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", query)
            .build()
        return try {
            val pinned = validatePublicHttpUrlAndResolve(htmlUrl)
            val safeClient = buildPinnedSafeClient(htmlUrl.host, pinned)
            val req = Request.Builder()
                .url(htmlUrl)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
            safeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return InternetSearchResponse(
                        success = false,
                        providerUsed = SearchProviderType.DUCKDUCKGO,
                        query = query,
                        errorMessage = "DuckDuckGo retornou HTTP ${resp.code}.",
                    )
                }
                val (html, _) = readBoundedUtf8(resp.body, MAX_WEB_BODY_BYTES)
                val parsed = parseDuckDuckGoHtml(html, maxResults)
                if (parsed.isNotEmpty()) {
                    return InternetSearchResponse(
                        success = true,
                        providerUsed = SearchProviderType.DUCKDUCKGO,
                        query = query,
                        results = parsed,
                    )
                }
                val iaResults = queryDuckDuckGoInstantAnswer(query, maxResults)
                InternetSearchResponse(
                    success = true,
                    providerUsed = SearchProviderType.DUCKDUCKGO,
                    query = query,
                    results = iaResults,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: UnknownHostException) {
            InternetSearchResponse(
                success = false,
                providerUsed = SearchProviderType.DUCKDUCKGO,
                query = query,
                errorMessage = "Dispositivo offline ou falha de DNS ao consultar DuckDuckGo.",
            )
        } catch (_: SocketTimeoutException) {
            InternetSearchResponse(
                success = false,
                providerUsed = SearchProviderType.DUCKDUCKGO,
                query = query,
                errorMessage = "Tempo esgotado na busca DuckDuckGo.",
            )
        } catch (t: Throwable) {
            InternetSearchResponse(
                success = false,
                providerUsed = SearchProviderType.DUCKDUCKGO,
                query = query,
                errorMessage = "Erro na busca DuckDuckGo: ${t.message ?: t::class.java.simpleName}",
            )
        }
    }

    private fun queryDuckDuckGoInstantAnswer(query: String, maxResults: Int): List<SearchResultItem> {
        val url = "https://api.duckduckgo.com/".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("format", "json")
            .addQueryParameter("no_html", "1")
            .build()
        return try {
            val pinned = validatePublicHttpUrlAndResolve(url)
            val safeClient = buildPinnedSafeClient(url.host, pinned)
            val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build()
            safeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val (raw, _) = readBoundedUtf8(resp.body, MAX_WEB_BODY_BYTES)
                val json = JSONObject(raw)
                val items = mutableListOf<SearchResultItem>()
                val absText = json.optString("AbstractText")
                val absUrl = json.optString("AbstractURL")
                val heading = json.optString("Heading").ifBlank { query }
                if (absText.isNotBlank() && absUrl.isNotBlank()) {
                    items.add(SearchResultItem(heading, absUrl, absText, "DuckDuckGo IA"))
                }
                val related = json.optJSONArray("RelatedTopics")
                if (related != null) {
                    for (i in 0 until related.length()) {
                        if (items.size >= maxResults) break
                        val topic = related.optJSONObject(i) ?: continue
                        val tUrl = topic.optString("FirstURL")
                        val tText = topic.optString("Text")
                        if (tUrl.isNotBlank() && tText.isNotBlank()) {
                            items.add(
                                SearchResultItem(
                                    title = tText.take(90),
                                    url = tUrl,
                                    snippet = tText,
                                    source = "DuckDuckGo",
                                ),
                            )
                        }
                    }
                }
                items
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
    }

    internal fun parseDuckDuckGoHtml(html: String, maxResults: Int): List<SearchResultItem> {
        val linkRegex = Regex(
            "<a[^>]*class=\"[^\"]*result__a[^\"]*\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        val snippetRegex = Regex(
            "class=\"[^\"]*result__snippet[^\"]*\"[^>]*>(.*?)</(?:a|div|span)>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        val links = linkRegex.findAll(html).toList()
        val snippets = snippetRegex.findAll(html).toList()
        val items = mutableListOf<SearchResultItem>()
        links.forEachIndexed { idx, match ->
            if (items.size >= maxResults) return@forEachIndexed
            val rawHref = decodeHtmlEntities(match.groupValues[1])
            val resolvedUrl = unwrapDuckDuckGoRedirect(rawHref)
            val title = stripTags(decodeHtmlEntities(match.groupValues[2])).trim()
            val snippet = snippets.getOrNull(idx)
                ?.let { stripTags(decodeHtmlEntities(it.groupValues[1])).trim() }
                .orEmpty()
            if (resolvedUrl.startsWith("http") && title.isNotBlank()) {
                items.add(SearchResultItem(title = title, url = resolvedUrl, snippet = snippet, source = "DuckDuckGo"))
            }
        }
        return items
    }

    private fun unwrapDuckDuckGoRedirect(href: String): String {
        val uddgIndex = href.indexOf("uddg=")
        if (uddgIndex >= 0) {
            val encoded = href.substring(uddgIndex + 5).substringBefore('&')
            return runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrElse { href }
        }
        return if (href.startsWith("//")) "https:$href" else href
    }

    internal fun stripHtmlToPlainText(html: String): String {
        val withoutScripts = html
            .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
            .replace(Regex("<style[^>]*>.*?</style>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
            .replace(Regex("<noscript[^>]*>.*?</noscript>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
        return stripTags(decodeHtmlEntities(withoutScripts))
            .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private fun extractHtmlTitle(html: String): String? {
        val match = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html) ?: return null
        return stripTags(decodeHtmlEntities(match.groupValues[1])).trim().takeIf { it.isNotBlank() }
    }

    private fun stripTags(input: String): String =
        input.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("</p>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), " ")

    private fun decodeHtmlEntities(input: String): String = input
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")

    private sealed interface RedirectOrPage {
        data class Redirect(val nextUrl: HttpUrl) : RedirectOrPage
        data class Page(val page: FetchedWebPage) : RedirectOrPage
    }

    companion object {
        private const val USER_AGENT = "JARVIS-Android/1.0 (+local-assistant)"
        private const val MAX_WEB_BODY_BYTES = 512 * 1024
        private const val MAX_REDIRECT_HOPS = 5

        fun isPublicRoamableAddress(addr: InetAddress): Boolean {
            if (addr.isAnyLocalAddress ||
                addr.isLoopbackAddress ||
                addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                addr.isMulticastAddress
            ) {
                return false
            }
            val bytes = addr.address
            return when (addr) {
                is Inet4Address -> isPublicIpv4(bytes)
                is Inet6Address -> isPublicIpv6(bytes)
                else -> false
            }
        }

        private fun isPublicIpv4(b: ByteArray): Boolean {
            if (b.size != 4) return false
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            if (b0 == 0) return false // 0.0.0.0/8
            if (b0 == 10) return false // 10.0.0.0/8
            if (b0 == 100 && b1 in 64..127) return false // 100.64.0.0/10 CGNAT
            if (b0 == 127) return false // 127.0.0.0/8 loopback
            if (b0 == 169 && b1 == 254) return false // 169.254.0.0/16 link-local / metadata
            if (b0 == 172 && b1 in 16..31) return false // 172.16.0.0/12
            if (b0 == 192 && b1 == 168) return false // 192.168.0.0/16
            if (b0 == 192 && b1 == 0 && ((b[2].toInt() and 0xFF) == 0 || (b[2].toInt() and 0xFF) == 2)) return false
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false // benchmark 198.18.0.0/15
            if (b0 >= 224) return false // multicast/reserved
            return true
        }

        private fun isPublicIpv6(b: ByteArray): Boolean {
            if (b.size != 16) return false
            val first = b[0].toInt() and 0xFF
            val second = b[1].toInt() and 0xFF
            // Unique local addresses fc00::/7
            if ((first and 0xFE) == 0xFC) return false
            // Link-local fe80::/10
            if (first == 0xFE && (second and 0xC0) == 0x80) return false
            // Multicast ff00::/8
            if (first == 0xFF) return false
            // IPv4-mapped ::ffff:a.b.c.d
            val isV4Mapped = (0 until 10).all { b[it].toInt() == 0 } &&
                (b[10].toInt() and 0xFF) == 0xFF &&
                (b[11].toInt() and 0xFF) == 0xFF
            if (isV4Mapped) {
                return isPublicIpv4(b.copyOfRange(12, 16))
            }
            return true
        }
    }
}
