package com.example.search

import com.example.data.local.entity.SearchProviderType
import com.example.data.repository.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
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

class InternetSearchManager(
    private val settingsRepository: SettingsRepository,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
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

        val parsedUrl = rawUrl.trim().toHttpUrlOrNull()
        if (parsedUrl == null || (parsedUrl.scheme != "https" && parsedUrl.scheme != "http")) {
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
            val req = Request.Builder()
                .url(parsedUrl)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val code = resp.code
                if (!resp.isSuccessful) {
                    return@withContext FetchedWebPage(
                        success = false,
                        url = resp.request.url.toString(),
                        statusCode = code,
                        title = null,
                        textContent = "",
                        errorMessage = "Erro HTTP $code ao acessar ${parsedUrl.host}.",
                    )
                }
                val rawBody = resp.body?.string()?.take(512_000).orEmpty()
                val title = extractHtmlTitle(rawBody)
                val cleanText = stripHtmlToPlainText(rawBody)
                val truncated = cleanText.length > maxChars
                FetchedWebPage(
                    success = true,
                    url = resp.request.url.toString(),
                    statusCode = code,
                    title = title,
                    textContent = cleanText.take(maxChars),
                    truncated = truncated,
                )
            }
        } catch (_: UnknownHostException) {
            FetchedWebPage(
                success = false,
                url = rawUrl,
                statusCode = null,
                title = null,
                textContent = "",
                errorMessage = "Sem conexão ou falha DNS ao resolver ${parsedUrl.host}.",
            )
        } catch (_: SocketTimeoutException) {
            FetchedWebPage(
                success = false,
                url = rawUrl,
                statusCode = null,
                title = null,
                textContent = "",
                errorMessage = "Tempo esgotado ao carregar ${parsedUrl.host}.",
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
            val req = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return InternetSearchResponse(
                        success = false,
                        providerUsed = SearchProviderType.SEARXNG,
                        query = query,
                        errorMessage = "SearXNG retornou HTTP ${resp.code}.",
                    )
                }
                val json = JSONObject(resp.body?.string().orEmpty())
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
            val req = Request.Builder()
                .url(htmlUrl)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return InternetSearchResponse(
                        success = false,
                        providerUsed = SearchProviderType.DUCKDUCKGO,
                        query = query,
                        errorMessage = "DuckDuckGo retornou HTTP ${resp.code}.",
                    )
                }
                val html = resp.body?.string().orEmpty()
                val parsed = parseDuckDuckGoHtml(html, maxResults)
                if (parsed.isNotEmpty()) {
                    return InternetSearchResponse(
                        success = true,
                        providerUsed = SearchProviderType.DUCKDUCKGO,
                        query = query,
                        results = parsed,
                    )
                }
                // Fallback para Instant Answer API oficial sem chave se HTML vier sem links orgânicos
                val iaResults = queryDuckDuckGoInstantAnswer(query, maxResults)
                InternetSearchResponse(
                    success = true,
                    providerUsed = SearchProviderType.DUCKDUCKGO,
                    query = query,
                    results = iaResults,
                )
            }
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
        return runCatching {
            val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val json = JSONObject(resp.body?.string().orEmpty())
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
        }.getOrDefault(emptyList())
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

    companion object {
        private const val USER_AGENT = "JARVIS-Android/1.0 (+local-assistant)"
    }
}
