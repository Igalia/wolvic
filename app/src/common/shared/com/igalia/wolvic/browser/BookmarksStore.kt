/* -*- Mode: Java; c-basic-offset: 4; tab-width: 4; indent-tabs-mode: nil; -*-
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package com.igalia.wolvic.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.ProcessLifecycleOwner
import com.igalia.wolvic.R
import com.igalia.wolvic.VRBrowserApplication
import com.igalia.wolvic.utils.SystemUtils
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.future.future
import mozilla.appservices.places.BookmarkRoot
import mozilla.components.concept.storage.BookmarkInfo
import mozilla.components.concept.storage.BookmarkNode
import mozilla.components.concept.storage.BookmarkNodeType
import mozilla.components.service.fxa.sync.SyncStatusObserver
import mozilla.components.support.base.log.logger.Logger
import mozilla.components.support.ktx.kotlin.toNormalizedUrl
import java.util.concurrent.CompletableFuture

const val DESKTOP_ROOT = "fake_desktop_root"

/** A folder that bookmarks can be moved into, with its depth for indented display. */
data class FolderTarget(val guid: String, val title: String, val level: Int)

/**
 * Flattens the folders of a bookmarks tree depth-first. Bookmarks, separators and the Places
 * root itself are skipped.
 */
internal fun computeFolderTargets(root: BookmarkNode, titles: Map<String, String>): List<FolderTarget> {
    val result = mutableListOf<FolderTarget>()

    fun visit(node: BookmarkNode, level: Int) {
        var childLevel = level
        if (node.type == BookmarkNodeType.FOLDER && node.guid != BookmarkRoot.Root.id) {
            result.add(FolderTarget(node.guid, titles[node.guid] ?: node.title ?: "", level))
            childLevel = level + 1
        }
        node.children?.forEach { visit(it, childLevel) }
    }

    visit(root, 0)
    return result
}

class BookmarksStore constructor(val context: Context) {

    private val LOGTAG = SystemUtils.createLogtag(BookmarksStore::class.java)

    companion object {
        private val coreRoots = listOf(
                DESKTOP_ROOT,
                BookmarkRoot.Mobile.id,
                BookmarkRoot.Unfiled.id,
                BookmarkRoot.Toolbar.id,
                BookmarkRoot.Menu.id
        )

        @JvmStatic
        fun isRoot(guid: String): Boolean {
            return coreRoots.contains(guid)
        }

        @JvmStatic
        fun allowDeletion(guid: String): Boolean {
            return coreRoots.contains(guid)
        }

        /** Whether the user may edit this node (the root folders may not). */
        @JvmStatic
        fun isEditable(guid: String): Boolean {
            return !coreRoots.contains(guid) && guid != BookmarkRoot.Root.id
        }

        /**
         * User-friendly titles for various internal bookmark folders.
         */
        fun rootTitles(context: Context): Map<String, String> {
            return mapOf(
                // "Virtual" desktop folder.
                DESKTOP_ROOT to context.getString(R.string.bookmarks_desktop_folder_title),
                // Our main root, in actuality the "mobile" root:
                BookmarkRoot.Mobile.id to context.getString(R.string.bookmarks_mobile_folder_title),
                // What we consider the "desktop" roots:
                BookmarkRoot.Menu.id to context.getString(R.string.bookmarks_desktop_menu_title),
                BookmarkRoot.Toolbar.id to context.getString(R.string.bookmarks_desktop_toolbar_title),
                BookmarkRoot.Unfiled.id to context.getString(R.string.bookmarks_desktop_unfiled_title)
            )
        }
    }

    private val listeners = ArrayList<BookmarkListener>()
    private var storage = (context.applicationContext as VRBrowserApplication).places.bookmarks
    private var titles = rootTitles(context)
    private val accountManager = (context.applicationContext as VRBrowserApplication).services.accountManager

    // Bookmarks might have changed during sync, so notify our listeners.
    private val syncStatusObserver = object : SyncStatusObserver {
        override fun onStarted() {}

        override fun onIdle() {
            Logger(LOGTAG).debug("Detected that sync is finished, notifying listeners")
            notifyListeners()
        }

        override fun onError(error: Exception?) {}
    }

    init {
        accountManager.registerForSyncEvents(
            syncStatusObserver, ProcessLifecycleOwner.get(), false
        )
    }

    // Update the folder strings after a language update
    fun onConfigurationChanged() {
        titles = rootTitles(context)
    }

    interface BookmarkListener {
        fun onBookmarksUpdated()
        fun onBookmarkAdded()
    }

    fun addListener(aListener: BookmarkListener) {
        if (!listeners.contains(aListener)) {
            listeners.add(aListener)
        }
    }

    fun removeListener(aListener: BookmarkListener) {
        listeners.remove(aListener)
    }

    fun removeAllListeners() {
        listeners.clear()
    }

    internal fun updateStorage() {
        storage = (context.applicationContext as VRBrowserApplication).places.bookmarks
        notifyListeners()
    }

    @OptIn(ExperimentalUnsignedTypes::class)
    fun getBookmarks(guid: String): CompletableFuture<List<BookmarkNode>?> = GlobalScope.future {
        when (guid) {
            BookmarkRoot.Mobile.id -> {
                // Construct a "virtual" desktop folder as the first bookmark item in the list.
                val withDesktopFolder = mutableListOf(
                    BookmarkNode(
                        BookmarkNodeType.FOLDER,
                        DESKTOP_ROOT,
                        BookmarkRoot.Mobile.id,
                        title = titles[DESKTOP_ROOT],
                        children = emptyList(),
                        position = null,
                        url = null,
                        dateAdded = java.util.Date().time,
                        lastModified = 0L
                    )
                )
                // Append all of the bookmarks in the mobile root.
                storage.getTree(BookmarkRoot.Mobile.id).getOrThrow()?.children?.let { withDesktopFolder.addAll(it) }
                withDesktopFolder
            }
            DESKTOP_ROOT -> {
                val root = storage.getTree(BookmarkRoot.Root.id).getOrThrow()
                root?.children
                    ?.filter { it.guid != BookmarkRoot.Mobile.id }
                    ?.map {
                        it.copy(title = titles[it.guid])
                    }
                }
            else -> {
                storage.getTree(guid).getOrThrow()?.children?.toList()
            }
        }
    }

    @OptIn(ExperimentalUnsignedTypes::class)
    fun addBookmark(aURL: String, aTitle: String) = GlobalScope.future {
        storage.addItem(BookmarkRoot.Mobile.id, aURL, aTitle, null)
        notifyAddedListeners()
    }

    fun deleteBookmarkByURL(aURL: String) = GlobalScope.future {
        val bookmark = getBookmarkByUrl(aURL)
        if (bookmark != null) {
            storage.deleteNode(bookmark.guid)
        }
        notifyListeners()
    }

    fun deleteBookmarkById(aId: String) = GlobalScope.future {
        storage.deleteNode(aId)
        notifyListeners()
    }

    @OptIn(ExperimentalUnsignedTypes::class)
    fun addFolder(title: String): CompletableFuture<String?> = GlobalScope.future {
        val name = title.trim()
        var guid: String? = null
        if (name.isNotEmpty()) {
            try {
                guid = storage.addFolder(BookmarkRoot.Mobile.id, name, 0u).getOrThrow()
            } catch (e: Exception) {
                Log.e(LOGTAG, "Failed to add folder: " + e.message)
            }
        }
        notifyListeners()
        guid
    }

    /**
     * Updates a bookmark. A null title, url or parentGuid is left unchanged; the others are
     * trimmed and must not be blank. Resolves to false if nothing was valid or the update failed.
     */
    fun updateBookmark(guid: String, title: String?, url: String?, parentGuid: String?): CompletableFuture<Boolean> = GlobalScope.future {
        val newTitle = title?.trim()
        val newUrl = url?.trim()?.let { if (it.isEmpty()) it else it.toNormalizedUrl() }
        var ok = false
        if (isEditable(guid) &&
                newTitle?.isEmpty() != true &&
                newUrl?.isEmpty() != true &&
                (parentGuid == null || (parentGuid != DESKTOP_ROOT && parentGuid != BookmarkRoot.Root.id))) {
            try {
                // Null fields mean "leave unchanged" in Places' updateBookmark. A null position
                // keeps the bookmark where it is, or appends it when the parent changes.
                storage.updateNode(guid, BookmarkInfo(parentGuid, null, newTitle, newUrl)).getOrThrow()
                ok = true
            } catch (e: Exception) {
                Log.e(LOGTAG, "Failed to update bookmark: " + e.message)
            }
        }
        notifyListeners()
        ok
    }

    /** All the folders a bookmark can be moved into, depth-first with their depth. */
    fun getFolderTargets(): CompletableFuture<List<FolderTarget>> = GlobalScope.future {
        val root = storage.getTree(BookmarkRoot.Root.id, true).getOrThrow()
        if (root == null) emptyList() else computeFolderTargets(root, titles)
    }

    fun isBookmarked(aURL: String): CompletableFuture<Boolean> = GlobalScope.future {
        getBookmarkByUrl(aURL) != null
    }

    @OptIn(ExperimentalUnsignedTypes::class)
    fun getTree(guid: String, recursive: Boolean): CompletableFuture<List<BookmarkNode>?> = GlobalScope.future {
        storage.getTree(guid, recursive).getOrThrow()?.children
                ?.map { it.copy(title = titles[it.guid]) }
    }

    fun searchBookmarks(query: String, limit: Int): CompletableFuture<List<BookmarkNode>> = GlobalScope.future {
        storage.searchBookmarks(query, limit).getOrThrow()
    }

    private suspend fun getBookmarkByUrl(aURL: String): BookmarkNode? {
        val bookmarks: List<BookmarkNode>? = storage.getBookmarksWithUrl(aURL).getOrThrow()
        if (bookmarks.isNullOrEmpty()) {
            return null
        }

        for (bookmark in bookmarks) {
            if (bookmark.url.equals(aURL)) {
                return bookmark
            }
        }

        return null
    }

    private fun notifyListeners() {
        if (listeners.size > 0) {
            val listenersCopy = ArrayList(listeners)
            Handler(Looper.getMainLooper()).post {
                for (listener in listenersCopy) {
                    listener.onBookmarksUpdated()
                }
            }
        }
    }

    private fun notifyAddedListeners() {
        if (listeners.size > 0) {
            val listenersCopy = ArrayList(listeners)
            Handler(Looper.getMainLooper()).post {
                for (listener in listenersCopy) {
                    listener.onBookmarkAdded()
                }
            }
        }
    }
}
