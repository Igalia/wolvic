package com.igalia.wolvic.browser

import mozilla.appservices.places.BookmarkRoot
import mozilla.components.concept.storage.BookmarkNode
import mozilla.components.concept.storage.BookmarkNodeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarksStoreTest {

    private fun folder(guid: String, vararg children: BookmarkNode, title: String? = guid) =
        BookmarkNode(BookmarkNodeType.FOLDER, guid, null, null, title, null, 0L, 0L, children.toList())

    private fun item(guid: String) =
        BookmarkNode(BookmarkNodeType.ITEM, guid, null, null, guid, "https://$guid.example", 0L, 0L, null)

    private val realRoots = listOf(
        BookmarkRoot.Mobile.id, BookmarkRoot.Menu.id, BookmarkRoot.Toolbar.id, BookmarkRoot.Unfiled.id
    )

    @Test
    fun isEditable_falseForRootsAndDesktop() {
        for (guid in realRoots + listOf(DESKTOP_ROOT, BookmarkRoot.Root.id)) {
            assertFalse(guid, BookmarksStore.isEditable(guid))
        }
        assertTrue(BookmarksStore.isEditable("randomGuid12"))
    }

    @Test
    fun folderTargets_skipsBookmarksAndRoot() {
        val root = folder(
            BookmarkRoot.Root.id,
            folder(BookmarkRoot.Mobile.id, item("i1"), folder("A", item("i2"), folder("A1"))),
            folder(BookmarkRoot.Menu.id),
            folder(BookmarkRoot.Toolbar.id),
            folder(BookmarkRoot.Unfiled.id, folder("U"))
        )
        val targets = computeFolderTargets(root, emptyMap())
        assertEquals(
            listOf(
                FolderTarget(BookmarkRoot.Mobile.id, BookmarkRoot.Mobile.id, 0),
                FolderTarget("A", "A", 1),
                FolderTarget("A1", "A1", 2),
                FolderTarget(BookmarkRoot.Menu.id, BookmarkRoot.Menu.id, 0),
                FolderTarget(BookmarkRoot.Toolbar.id, BookmarkRoot.Toolbar.id, 0),
                FolderTarget(BookmarkRoot.Unfiled.id, BookmarkRoot.Unfiled.id, 0),
                FolderTarget("U", "U", 1)
            ),
            targets
        )
    }

    @Test
    fun folderTargets_usesRootTitles() {
        val root = folder(
            BookmarkRoot.Root.id,
            folder(BookmarkRoot.Mobile.id, folder("A", title = null), title = "raw")
        )
        val targets = computeFolderTargets(root, mapOf(BookmarkRoot.Mobile.id to "Mobile bookmarks"))
        assertEquals("Mobile bookmarks", targets[0].title)
        assertEquals("", targets[1].title)
    }
}
