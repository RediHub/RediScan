package com.redisense.rediscan.sync.webdav

/**
 * DAV root builders + escaping. Unlike Drive, WebDAV paths are real
 * filesystem paths — no folder-id resolution/duplicate-name machinery
 * needed (SPEC: "the WebDAV adapter uses the same table with
 * `remoteId == path`. Uniform.").
 */
object WebDavPaths {
    fun filesRoot(username: String): String = "/remote.php/dav/files/${encodeSegment(username)}"

    fun uploadsRoot(username: String): String = "/remote.php/dav/uploads/${encodeSegment(username)}"

    /** Full DAV href for an app-relative path under this user's files root, e.g. "RediScanApp/.scandoc/log/...". */
    fun href(username: String, relativePath: String): String =
        filesRoot(username) + "/" + splitSegments(relativePath).joinToString("/") { encodeSegment(it) }

    /** Non-empty ancestor->leaf segments of a slash-separated path (leading/trailing/doubled slashes tolerated). Rejects `.`, `..`, control chars, `?`, `#`, and `\\`. */
    fun splitSegments(path: String): List<String> = path.split('/').filter { it.isNotEmpty() }.onEach { validateSegment(it) }

    /** Percent-encodes one path segment for use in a DAV URL (space, unicode, etc — never encodes '/' since callers pass single segments). */
    fun encodeSegment(segment: String): String {
        validateSegment(segment)
        return java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
    }

    private fun validateSegment(segment: String) {
        require(segment.isNotEmpty() && segment != "." && segment != "..") { "Invalid WebDAV path segment: '$segment'" }
        require(segment.none { it.isISOControl() || it == '\\' || it == '?' || it == '#' || it == '/' }) {
            "Unsafe character in WebDAV path segment"
        }
    }
}
