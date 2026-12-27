package com.redisense.rediscan.sync.webdav

import java.io.ByteArrayInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * Pure XML builders/parsers for WebDAV's `sync-collection` REPORT (RFC 6578)
 * — no I/O, callers own the HTTP round trip. Uses `javax.xml` (plain JDK,
 * not `android.util.Xml`) deliberately: `android.util.Xml` is an unmocked
 * Android-framework stub under this project's plain-JUnit unit tests (no
 * Robolectric anywhere in this codebase) and would throw at test time —
 * `javax.xml.parsers.DocumentBuilderFactory` is real, dependency-free, and
 * actually runs under a JVM test.
 */
object WebDavXml {

    /** [syncToken] null/blank requests an initial full sync per RFC 6578 §3.3. */
    fun buildSyncCollectionRequestBody(syncToken: String?): String =
        """
        <?xml version="1.0" encoding="utf-8" ?>
        <d:sync-collection xmlns:d="DAV:">
          <d:sync-token>${escapeXml(syncToken.orEmpty())}</d:sync-token>
          <d:sync-level>1</d:sync-level>
          <d:prop>
            <d:getetag/>
          </d:prop>
        </d:sync-collection>
        """.trimIndent()

    private fun escapeXml(value: String): String = buildString(value.length) {
        for (c in value) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }

    /** `PROPFIND` body requesting `getetag` + `resourcetype` (the latter distinguishes a collection/directory from a file). */
    fun buildPropfindGetetagBody(): String =
        """
        <?xml version="1.0" encoding="utf-8" ?>
        <d:propfind xmlns:d="DAV:">
          <d:prop>
            <d:getetag/>
            <d:resourcetype/>
          </d:prop>
        </d:propfind>
        """.trimIndent()

    data class MultistatusEntry(val href: String, val etag: String?, val statusCode: Int, val isCollection: Boolean = false)
    data class SyncCollectionResult(val entries: List<MultistatusEntry>, val syncToken: String?)

    /** Parses a `sync-collection`/PROPFIND multistatus response body. */
    fun parseMultistatus(xml: String): SyncCollectionResult {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            isXIncludeAware = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = factory.newDocumentBuilder()
            .parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))

        // ponytail: only the first <propstat> per <response> is read (typical single-status-group
        // case). A server emitting multiple propstat groups for one href would need per-group
        // handling — add if a real server is observed doing that.
        val entries = doc.getElementsByTagNameNS("DAV:", "response").asElementList().map { response ->
            val href = response.firstChildText("DAV:", "href").orEmpty()
            val propstat = response.firstChildElement("DAV:", "propstat")
            val statusLine = propstat?.firstChildText("DAV:", "status").orEmpty()
            val statusCode = Regex("""HTTP/\d\.\d (\d{3})""").find(statusLine)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val prop = propstat?.firstChildElement("DAV:", "prop")
            val etag = prop?.firstChildText("DAV:", "getetag")
            val isCollection = prop?.firstChildElement("DAV:", "resourcetype")?.firstChildElement("DAV:", "collection") != null
            MultistatusEntry(href = href, etag = etag, statusCode = statusCode, isCollection = isCollection)
        }
        val syncToken = doc.getElementsByTagNameNS("DAV:", "sync-token").asElementList().firstOrNull()?.textContent
        return SyncCollectionResult(entries, syncToken)
    }

    private fun org.w3c.dom.NodeList.asElementList(): List<Element> =
        (0 until length).mapNotNull { item(it) as? Element }

    private fun Element.firstChildElement(ns: String, localName: String): Element? =
        getElementsByTagNameNS(ns, localName).let { list -> (0 until list.length).map { list.item(it) } }
            .filterIsInstance<Element>()
            .firstOrNull { it.parentNode === this }

    private fun Element.firstChildText(ns: String, localName: String): String? =
        firstChildElement(ns, localName)?.textContent
}
