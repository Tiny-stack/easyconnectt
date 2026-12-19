package us.easyconnect.pcremote.net

import java.io.IOException

/** One item in a folder on the PC. */
data class RemoteEntry(
    val name: String,
    val isDir: Boolean,
    val size: Long,
    /** Last change, in seconds since 1970. */
    val modifiedSeconds: Long,
)

/** A folder's contents; [truncated] if the PC had more than it sent. */
data class Listing(val entries: List<RemoteEntry>, val truncated: Boolean) {
    /** Folders first, then by name, ignoring case. */
    fun sorted() = copy(
        entries = entries.sortedWith(
            compareByDescending<RemoteEntry> { it.isDir }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
        ),
    )
}

/**
 * The PC refused a browse request. [code] is the one-word reason it sent, or
 * one made up here ("over-limit").
 */
class BrowseException(val code: String) : IOException(code)
