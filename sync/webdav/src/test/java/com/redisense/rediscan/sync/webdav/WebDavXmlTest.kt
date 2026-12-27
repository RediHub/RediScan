package com.redisense.rediscan.sync.webdav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavXmlTest {

    @Test
    fun buildSyncCollectionRequestBody_emptyTokenForInitialSync() {
        val body = WebDavXml.buildSyncCollectionRequestBody(null)
        assertTrue(body.contains("<d:sync-token></d:sync-token>"))
        assertTrue(body.contains("<d:sync-level>1</d:sync-level>"))
    }

    @Test
    fun buildSyncCollectionRequestBody_includesGivenToken() {
        val body = WebDavXml.buildSyncCollectionRequestBody("http://example.com/ns/sync/42")
        assertTrue(body.contains("<d:sync-token>http://example.com/ns/sync/42</d:sync-token>"))
    }

    @Test
    fun parseMultistatus_parsesPresentEntryWithEtagAnd200() {
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/remote.php/dav/files/alice/RediScanApp/.scandoc/log/dev-A/000001.jsonl</d:href>
                <d:propstat>
                  <d:prop><d:getetag>"abc123"</d:getetag></d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
              <d:sync-token>http://example.com/ns/sync/1234</d:sync-token>
            </d:multistatus>
        """.trimIndent()

        val result = WebDavXml.parseMultistatus(xml)

        assertEquals(1, result.entries.size)
        assertEquals("/remote.php/dav/files/alice/RediScanApp/.scandoc/log/dev-A/000001.jsonl", result.entries[0].href)
        assertEquals("\"abc123\"", result.entries[0].etag)
        assertEquals(200, result.entries[0].statusCode)
        assertEquals("http://example.com/ns/sync/1234", result.syncToken)
    }

    @Test
    fun parseMultistatus_parsesRemovedEntryWith404AndNullEtag() {
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/remote.php/dav/files/alice/RediScanApp/removed.jsonl</d:href>
                <d:propstat>
                  <d:status>HTTP/1.1 404 Not Found</d:status>
                </d:propstat>
              </d:response>
              <d:sync-token>http://example.com/ns/sync/1235</d:sync-token>
            </d:multistatus>
        """.trimIndent()

        val result = WebDavXml.parseMultistatus(xml)

        assertEquals(1, result.entries.size)
        assertNull(result.entries[0].etag)
        assertEquals(404, result.entries[0].statusCode)
    }

    @Test
    fun parseMultistatus_multipleResponsesAllParsed() {
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/a.jsonl</d:href>
                <d:propstat><d:prop><d:getetag>"e1"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
              <d:response>
                <d:href>/b.jsonl</d:href>
                <d:propstat><d:prop><d:getetag>"e2"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
              <d:sync-token>tok</d:sync-token>
            </d:multistatus>
        """.trimIndent()

        val result = WebDavXml.parseMultistatus(xml)

        assertEquals(2, result.entries.size)
        assertEquals("tok", result.syncToken)
    }

    @Test
    fun parseMultistatus_collectionResourcetype_detectedAsCollection() {
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/remote.php/dav/files/alice/RediScanApp/.scandoc/log/dev-A/</d:href>
                <d:propstat>
                  <d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/remote.php/dav/files/alice/RediScanApp/.scandoc/log/dev-A/000001.jsonl</d:href>
                <d:propstat>
                  <d:prop><d:getetag>"e1"</d:getetag><d:resourcetype/></d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()

        val result = WebDavXml.parseMultistatus(xml)

        assertEquals(true, result.entries[0].isCollection)
        assertEquals(false, result.entries[1].isCollection)
    }

    @Test
    fun parseMultistatus_noSyncTokenPresent_nullNotCrash() {
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/a.jsonl</d:href>
                <d:propstat><d:prop><d:getetag>"e1"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()

        val result = WebDavXml.parseMultistatus(xml)

        assertNull(result.syncToken)
    }

    @Test
    fun buildSyncCollectionRequestBody_escapesXmlSpecialCharacters() {
        val body = WebDavXml.buildSyncCollectionRequestBody("tok&<x>\"'1")
        assertTrue(body.contains("<d:sync-token>tok&amp;&lt;x&gt;&quot;&apos;1</d:sync-token>"))
    }

    @Test
    fun parseMultistatus_rejectsDoctypeDecl() {
        val xxe = """
            <?xml version="1.0"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <d:multistatus xmlns:d="DAV:">
              <d:sync-token>&xxe;</d:sync-token>
            </d:multistatus>
        """.trimIndent()
        org.junit.Assert.assertThrows(Exception::class.java) {
            WebDavXml.parseMultistatus(xxe)
        }
    }
}
