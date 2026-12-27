package com.redisense.rediscan.sync.webdav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebDavDeltaSyncHrefTest {

    @Test
    fun preservesLiteralPlusAndDecodesPercent20() {
        assertEquals("A+B/My File.jpg", hrefToRelativePathSafe("/remote.php/dav/files/alice/RediScanApp/A+B/My%20File.jpg"))
    }

    @Test
    fun rejectsTraversalAndMalformedPercentEncoding() {
        assertNull(hrefToRelativePathSafe("/remote.php/dav/files/alice/RediScanApp/../secret"))
        assertNull(hrefToRelativePathSafe("/remote.php/dav/files/alice/RediScanApp/%2e%2e/secret"))
        assertNull(hrefToRelativePathSafe("/remote.php/dav/files/alice/RediScanApp/./file"))
        assertNull(hrefToRelativePathSafe("/remote.php/dav/files/alice/RediScanApp/bad%2"))
        assertNull(hrefToRelativePathSafe("/remote.php/dav/files/alice/RediScanApp/bad%ZZ"))
        assertNull(hrefToRelativePathSafe("/remote.php/dav/files/alice/RediScanApp/a\\b"))
    }
}
