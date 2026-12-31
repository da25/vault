package vault.medialibrary.http

import java.net.URI

private val ALLOWED_HTTP_SCHEMES = setOf("http", "https")

/** Validates that [uri] is an absolute HTTP(S) base URL without embedded credentials, query, or fragment. */
fun requireHttpBaseUri(uri: URI, propertyName: String) {
    require(uri.isAbsolute && uri.scheme in ALLOWED_HTTP_SCHEMES && uri.host != null) {
        "$propertyName must be an absolute HTTP(S) URL"
    }
    require(uri.rawQuery == null && uri.rawFragment == null && uri.userInfo == null) {
        "$propertyName must not contain credentials, query parameters or fragments"
    }
}
