package us.easyconnect.pcremote.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowseProtocolTest {

    @Test fun pathsAreEncodedPerName() {
        assertEquals("/", Protocol.browsePath(emptyList()))
        assertEquals("/Documents/My+Reports", Protocol.browsePath(listOf("Documents", "My Reports")))
        // A slash or a plus in a name can't be mistaken for structure.
        assertEquals("/a%2Fb/1%2B1", Protocol.browsePath(listOf("a/b", "1+1")))
        assertEquals("/%C3%A9.txt", Protocol.browsePath(listOf("é.txt")))
    }

    @Test fun entriesParse() {
        assertEquals(RemoteEntry("My file+1 é.txt", false, 8, 1700000000),
            Protocol.parseEntry("f 8 1700000000 My+file%2B1+%C3%A9.txt"))
        assertEquals(RemoteEntry("docs", true, 0, 5), Protocol.parseEntry("d 0 5 docs"))
        // Spaces at the ends are part of the name and must survive.
        assertEquals(" odd ", Protocol.parseEntry("f 1 1 +odd+")!!.name)
    }

    @Test fun badEntriesAreDropped() {
        listOf(
            "", "f", "f 1 2", "x 1 2 name", "f -1 2 name", "f one 2 name", "f 1 two name",
            "f 1 2 a%2Fb", "f 1 2 ..", "f 1 2 %2E%2E", "f 1 2 %ZZ", "f 1 2 ",
        ).forEach { assertNull(it, Protocol.parseEntry(it)) }
    }

    @Test fun foldersSortFirstThenByNameIgnoringCase() {
        val l = Listing(
            listOf(
                RemoteEntry("b.txt", false, 1, 1), RemoteEntry("Zed", true, 0, 1),
                RemoteEntry("a.txt", false, 1, 1), RemoteEntry("apple", true, 0, 1),
            ),
            truncated = false,
        ).sorted()
        assertEquals(listOf("apple", "Zed", "a.txt", "b.txt"), l.entries.map { it.name })
    }
}
