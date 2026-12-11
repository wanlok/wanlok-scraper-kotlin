package com.wanlok.scraper.work

import android.content.Context
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.wanlok.scraper.data.DataSelector
import com.wanlok.scraper.data.FieldSelector
import com.wanlok.scraper.data.PageSelector
import com.wanlok.scraper.data.ScrapedItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** A page could not be scraped. The message is the reason shown in the log and the snapshot. */
class ScrapeException(message: String) : Exception(message)

/**
 * Loads a page in a WebView (the system browser engine, so JavaScript runs like in Chrome) and
 * reads from it: the text of the elements a task's data selector describes, or the URLs of the
 * pages of a list.
 */
object PageScraper {
    private const val LOAD_TIMEOUT_MS = 30_000L

    // After the page has loaded its scripts may still be building the content, so the selector is
    // tried every POLL_MS until something matches or MATCH_TIMEOUT_MS has passed.
    private const val MATCH_TIMEOUT_MS = 10_000L
    private const val POLL_MS = 250L

    // How many browsed pages are loaded at the same time. Each is a WebView, so it can't be large.
    private const val MAX_BROWSES = 10

    // Reads a node's text, or its attribute. href and src are read as properties, which give the full
    // URL even if the page wrote a relative one. Other attributes are read as written. The value is
    // null if the node has no such attribute.
    private val READ_JS = """
        function text(node) {
            return (node.textContent || '').replace(/\s+/g, ' ').trim();
        }
        function value(node, attr) {
            if (attr === null) return text(node);
            if (!node.hasAttribute(attr)) return null;
            var v = node[attr];
            return (attr === 'href' || attr === 'src') && typeof v === 'string'
                ? v : node.getAttribute(attr);
        }
    """.trimIndent()

    /**
     * The pages that fields with `/browse` have opened so far in one run: the page URL, then each
     * `/select` read on it and what it gave (null if nothing). A page is opened once per run,
     * however many items or fields point to it.
     */
    class Browsed {
        internal val pages = HashMap<String, MutableMap<String, String?>>()
    }

    /** A `/select` that is not a valid selector. It fails the run, unlike a page that won't load. */
    private class InvalidFieldSelector(val field: String) : Exception()

    /** What opening a browsed page gave: each `/select` read on it, and why it didn't load, if so. */
    private class BrowsedPage(val values: Map<String, String?>, val error: String?)

    /**
     * What [dataSelector] describes, one item per matching element in page order. A field with
     * `/browse` is read from the page its link points to (see [Browsed]), and [log] is told how
     * that goes (progress, and pages that failed). Throws [ScrapeException].
     */
    suspend fun scrape(
        context: Context,
        url: String,
        dataSelector: DataSelector,
        browsed: Browsed = Browsed(),
        log: (String) -> Unit = {}
    ): List<ScrapedItem> {
        val items = withPage(context, url) { webView -> waitForMatches(webView, dataSelector) }
        return if (dataSelector is DataSelector.Fields) {
            resolveBrowses(context, items, dataSelector, browsed, log)
        } else {
            items
        }
    }

    /**
     * The URLs of all the pages of the list that starts at [url] (page 1), in order, worked out
     * from the links that [pageSelector] matches on that page. The query parameter that holds the
     * page number comes from [PageUrls.pageParams]. For [skipPage1] see [PageUrls.build]. Throws
     * [ScrapeException].
     */
    suspend fun pageUrls(
        context: Context,
        url: String,
        pageSelector: PageSelector,
        skipPage1: Boolean
    ): List<String> =
        withPage(context, url) { webView ->
            val selector = pageSelector.selector
            val links = pollUntilNotEmpty { queryLinks(webView, selector) }
            if (links.isEmpty()) throw ScrapeException("page_selector matched nothing: $selector")
            val params = PageUrls.pageParams(links)
            if (params.size > 1) {
                throw ScrapeException(
                    "can't tell which parameter is the page number: ${params.joinToString()}"
                )
            }
            params.firstOrNull()?.let { PageUrls.build(url, it, links, skipPage1) }?.distinct()
                ?: throw ScrapeException("no links with a page number")
        }

    /** Loads [url] in a WebView and runs [block] on the loaded page. Then destroys the WebView. */
    private suspend fun <T> withPage(
        context: Context,
        url: String,
        block: suspend (WebView) -> T
    ): T =
        // A WebView must be created and used on the main thread.
        withContext(Dispatchers.Main) {
            val webView = WebView(context.applicationContext)
            try {
                webView.settings.javaScriptEnabled = true
                val loaded = CompletableDeferred<Unit>()
                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        loaded.complete(Unit)
                    }

                    override fun onReceivedError(
                        view: WebView,
                        request: WebResourceRequest,
                        error: WebResourceError
                    ) {
                        if (request.isForMainFrame) {
                            loaded.completeExceptionally(ScrapeException(error.description.toString()))
                        }
                    }

                    override fun onReceivedHttpError(
                        view: WebView,
                        request: WebResourceRequest,
                        errorResponse: WebResourceResponse
                    ) {
                        if (request.isForMainFrame) {
                            loaded.completeExceptionally(ScrapeException("HTTP ${errorResponse.statusCode}"))
                        }
                    }
                }
                webView.loadUrl(url)
                withTimeoutOrNull(LOAD_TIMEOUT_MS) { loaded.await() }
                    ?: throw ScrapeException("page took too long to load")
                block(webView)
            } finally {
                webView.destroy()
            }
        }

    /** Reads until something comes back. Returns an empty list if nothing did in time. */
    private suspend fun <T> pollUntilNotEmpty(read: suspend () -> List<T>): List<T> {
        var items = read()
        withTimeoutOrNull(MATCH_TIMEOUT_MS) {
            while (items.isEmpty()) {
                delay(POLL_MS)
                items = read()
            }
        }
        return items
    }

    private suspend fun waitForMatches(
        webView: WebView,
        dataSelector: DataSelector
    ): List<ScrapedItem> = pollUntilNotEmpty { query(webView, dataSelector) }

    private suspend fun query(webView: WebView, dataSelector: DataSelector): List<ScrapedItem> {
        val container: String
        val attribute: AttributeSelector?
        val fields: JSONObject?
        when (dataSelector) {
            is DataSelector.Text -> {
                attribute = AttributeSelector.parse(dataSelector.selector)
                container = attribute.css
                fields = null
            }
            is DataSelector.Fields -> {
                attribute = null
                container = dataSelector.container
                // Each field is { s: the CSS selector, a: the attribute to read, or null for the text }.
                // A field with /browse reads its link here. The page it leads to is read afterwards.
                fields = JSONObject()
                dataSelector.fields.forEach { (name, field) ->
                    val parsed = AttributeSelector.parse(
                        when (field) {
                            is FieldSelector.Plain -> field.selector
                            is FieldSelector.Browse -> field.browse
                        }
                    )
                    fields.put(
                        name,
                        JSONObject().put("s", parsed.css).put("a", parsed.attribute ?: JSONObject.NULL)
                    )
                }
            }
        }
        val attributeName = attribute?.attribute?.let { JSONObject.quote(it) } ?: "null"

        // Without fields each container gives its text, or its attribute if the selector ends with
        // @name (a container without that attribute gives nothing). With fields each gives an
        // object, with null for a field that isn't found inside it or has no such attribute.
        val result = evaluate(
            webView,
            """
            (function() {
                var fields = ${fields ?: "null"};
                var attr = $attributeName;
                $READ_JS
                var nodes;
                try {
                    nodes = document.querySelectorAll(${JSONObject.quote(container)});
                } catch (e) {
                    return JSON.stringify({ invalid: true });
                }
                var items = [];
                for (var i = 0; i < nodes.length; i++) {
                    if (fields === null) {
                        var single = value(nodes[i], attr);
                        if (single !== null) items.push(single);
                        continue;
                    }
                    var item = {};
                    for (var name in fields) {
                        try {
                            var s = fields[name].s;
                            // An empty selector or :scope is the container itself.
                            var found = (s === '' || s === ':scope') ? nodes[i] : nodes[i].querySelector(s);
                            item[name] = found ? value(found, fields[name].a) : null;
                        } catch (e) {
                            return JSON.stringify({ invalidField: name });
                        }
                    }
                    items.push(item);
                }
                return JSON.stringify({ items: items });
            })()
            """.trimIndent()
        )
        if (result.optBoolean("invalid")) throw ScrapeException("invalid data selector")
        val invalidField = result.optString("invalidField")
        if (invalidField.isNotEmpty()) throw ScrapeException("invalid selector for field $invalidField")

        val items = result.getJSONArray("items")
        return List(items.length()) { index ->
            when (dataSelector) {
                is DataSelector.Text -> ScrapedItem.Text(items.getString(index))
                is DataSelector.Fields -> {
                    val item = items.getJSONObject(index)
                    // Keep the order of the task's fields.
                    ScrapedItem.Fields(
                        dataSelector.fields.keys.associateWith { name ->
                            if (item.isNull(name)) null else item.getString(name)
                        }
                    )
                }
            }
        }
    }

    /**
     * Fills in the fields with `/browse`. At this point such a field holds the URL its link gave (or
     * null). Each distinct URL is loaded once per run, at most [MAX_BROWSES] at a time, and every
     * `/select` that is needed from it is read from that one load. A field is null if it has no
     * link, the page doesn't load or nothing matches. An invalid `/select` fails the run. [log] gets
     * the progress every 10 pages and after the last, and at the end how many did
     * not load and how many had no match. The progress is just `done/total`.
     */
    private suspend fun resolveBrowses(
        context: Context,
        items: List<ScrapedItem>,
        dataSelector: DataSelector.Fields,
        browsed: Browsed,
        log: (String) -> Unit
    ): List<ScrapedItem> {
        val browses = dataSelector.fields.mapNotNull { (name, field) ->
            (field as? FieldSelector.Browse)?.let { name to it }
        }.toMap()
        if (browses.isEmpty()) return items

        // For each URL not read yet: the selects wanted from it, each with a field that uses it.
        val wanted = LinkedHashMap<String, LinkedHashMap<String, String>>()
        for (item in items) {
            val values = (item as ScrapedItem.Fields).values
            for ((name, browse) in browses) {
                val url = values[name]?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    ?: continue
                if (browsed.pages[url]?.containsKey(browse.select) != true) {
                    wanted.getOrPut(url) { LinkedHashMap() }[browse.select] = name
                }
            }
        }

        val total = wanted.size
        val limit = Semaphore(MAX_BROWSES)
        val finished = AtomicInteger()
        val read = try {
            coroutineScope {
                wanted.map { (url, selects) ->
                    async {
                        limit.withPermit {
                            val page = readBrowsed(context, url, selects)
                            val count = finished.incrementAndGet()
                            if (count % MAX_BROWSES == 0 || count == total) log("$count/$total")
                            url to page
                        }
                    }
                }.awaitAll()
            }
        } catch (e: InvalidFieldSelector) {
            throw ScrapeException("invalid selector for field ${e.field}")
        }
        read.forEach { (url, page) -> browsed.pages.getOrPut(url) { HashMap() } += page.values }

        val failed = read.filter { it.second.error != null }
        if (failed.isNotEmpty()) {
            log("${failed.size} of ${pages(total)} did not load (${failed.first().second.error})")
        }
        val noMatch = read.count { (_, page) -> page.error == null && page.values.values.all { it == null } }
        if (noMatch > 0) log("${pages(noMatch)} had no match")

        return items.map { item ->
            ScrapedItem.Fields(
                (item as ScrapedItem.Fields).values.mapValues { (name, value) ->
                    val browse = browses[name]
                    if (browse == null) value else value?.let { browsed.pages[it]?.get(browse.select) }
                }
            )
        }
    }

    private fun pages(number: Int) = if (number == 1) "1 page" else "$number pages"

    /** Loads [url] and reads each of [selects] (a selector, with a field that uses it) from it. */
    private suspend fun readBrowsed(
        context: Context,
        url: String,
        selects: Map<String, String>
    ): BrowsedPage = try {
        BrowsedPage(
            withPage(context, url) { webView ->
                selects.mapValues { (select, field) ->
                    pollUntilNotEmpty { listOfNotNull(queryFirst(webView, select, field)) }.firstOrNull()
                }
            },
            error = null
        )
    } catch (e: ScrapeException) {
        // The page did not load. The fields that wanted it are null, and the rest of the run goes on.
        BrowsedPage(selects.mapValues { null }, error = e.message)
    }

    /**
     * The first value [select] gives on the loaded page: the text, or the attribute if it ends with
     * @name, of the first matching element that has one. Null if there is none. [field] names the
     * field, for the error if [select] is not valid.
     */
    private suspend fun queryFirst(webView: WebView, select: String, field: String): String? {
        val parsed = AttributeSelector.parse(select)
        val attributeName = parsed.attribute?.let { JSONObject.quote(it) } ?: "null"
        val result = evaluate(
            webView,
            """
            (function() {
                var attr = $attributeName;
                $READ_JS
                var nodes;
                try {
                    nodes = document.querySelectorAll(${JSONObject.quote(parsed.css)});
                } catch (e) {
                    return JSON.stringify({ invalid: true });
                }
                for (var i = 0; i < nodes.length; i++) {
                    var v = value(nodes[i], attr);
                    if (v !== null) return JSON.stringify({ found: v });
                }
                return JSON.stringify({});
            })()
            """.trimIndent()
        )
        if (result.optBoolean("invalid")) throw InvalidFieldSelector(field)
        return if (result.has("found")) result.getString("found") else null
    }

    /** The absolute URL of every element [selector] matches that has an href. */
    private suspend fun queryLinks(webView: WebView, selector: String): List<String> {
        // For a link, node.href is the full address, even if the page wrote a relative one.
        val result = evaluate(
            webView,
            """
            (function() {
                var nodes;
                try {
                    nodes = document.querySelectorAll(${JSONObject.quote(selector)});
                } catch (e) {
                    return JSON.stringify({ invalid: true });
                }
                return JSON.stringify({ links: Array.from(nodes, function(node) {
                    return typeof node.href === 'string' ? node.href : '';
                }) });
            })()
            """.trimIndent()
        )
        if (result.optBoolean("invalid")) throw ScrapeException("invalid page_selector")

        val links = result.getJSONArray("links")
        return List(links.length()) { links.getString(it) }.filter { it.isNotEmpty() }
    }

    /** Runs [script], which returns JSON text, in the page and parses what it returns. */
    private suspend fun evaluate(webView: WebView, script: String): JSONObject {
        // evaluateJavascript hands back the script's result as JSON, so a string comes back quoted.
        val raw = suspendCancellableCoroutine<String?> { continuation ->
            webView.evaluateJavascript(script) { continuation.resume(it) }
        }
        val text = raw?.let { JSONTokener(it).nextValue() as? String }
            ?: throw ScrapeException("could not read the page")
        return JSONObject(text)
    }
}