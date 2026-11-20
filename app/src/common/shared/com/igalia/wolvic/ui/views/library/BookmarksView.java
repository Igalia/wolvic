/* -*- Mode: Java; c-basic-offset: 4; tab-width: 4; indent-tabs-mode: nil; -*-
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package com.igalia.wolvic.ui.views.library;

import static com.igalia.wolvic.ui.widgets.settings.SettingsView.SettingViewType.FXA;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.databinding.DataBindingUtil;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.igalia.wolvic.R;
import com.igalia.wolvic.VRBrowserActivity;
import com.igalia.wolvic.VRBrowserApplication;
import com.igalia.wolvic.browser.Accounts;
import com.igalia.wolvic.browser.BookmarksStore;
import com.igalia.wolvic.browser.FolderTarget;
import com.igalia.wolvic.browser.SettingsStore;
import com.igalia.wolvic.browser.engine.Session;
import com.igalia.wolvic.browser.engine.SessionStore;
import com.igalia.wolvic.databinding.BookmarksBinding;
import com.igalia.wolvic.telemetry.TelemetryService;
import com.igalia.wolvic.ui.adapters.Bookmark;
import com.igalia.wolvic.ui.adapters.BookmarkAdapter;
import com.igalia.wolvic.ui.callbacks.BookmarkItemCallback;
import com.igalia.wolvic.ui.callbacks.BookmarksCallback;
import com.igalia.wolvic.ui.callbacks.LibraryContextMenuCallback;
import com.igalia.wolvic.ui.viewmodel.BookmarksViewModel;
import com.igalia.wolvic.ui.widgets.UIWidget;
import com.igalia.wolvic.ui.widgets.WidgetPlacement;
import com.igalia.wolvic.ui.widgets.WindowWidget;
import com.igalia.wolvic.ui.widgets.dialogs.EditBookmarkDialogWidget;
import com.igalia.wolvic.ui.widgets.dialogs.PromptDialogWidget;
import com.igalia.wolvic.ui.widgets.dialogs.UIDialog;
import com.igalia.wolvic.ui.widgets.menus.library.BookmarksContextMenuWidget;
import com.igalia.wolvic.ui.widgets.menus.library.LibraryContextMenuWidget;
import com.igalia.wolvic.ui.widgets.prompts.TextPromptWidget;
import com.igalia.wolvic.utils.SystemUtils;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import mozilla.appservices.places.BookmarkRoot;
import mozilla.components.concept.storage.BookmarkNode;
import mozilla.components.concept.storage.BookmarkNodeType;
import mozilla.components.concept.sync.AccountObserver;
import mozilla.components.concept.sync.AuthFlowError;
import mozilla.components.concept.sync.AuthType;
import mozilla.components.concept.sync.OAuthAccount;
import mozilla.components.concept.sync.Profile;
import mozilla.components.service.fxa.SyncEngine;
import mozilla.components.service.fxa.sync.SyncReason;
import mozilla.components.service.fxa.sync.SyncStatusObserver;

public class BookmarksView extends LibraryView implements BookmarksStore.BookmarkListener {

    private static final String LOGTAG = SystemUtils.createLogtag(BookmarksView.class);

    private static final boolean ACCOUNTS_UI_ENABLED = false;

    private BookmarksBinding mBinding;
    private Accounts mAccounts;
    private BookmarkAdapter mBookmarkAdapter;
    private LinearLayoutManager mLayoutManager;
    private BookmarksViewModel mViewModel;
    private List<BookmarkNode> mCachedBookmarkItems;
    // The edit bookmark dialog being shown, if any. Only one at a time.
    private EditBookmarkDialogWidget mEditDialog;
    // True while the folders for the edit bookmark dialog are being loaded.
    private volatile boolean mLoadingFolderTargets;
    private UIDialog mActiveDialog;
    private boolean mScrollToNewFolderOnNextRefresh;

    public BookmarksView(Context aContext, @NonNull LibraryPanel delegate) {
        super(aContext, delegate);
        initialize();
    }

    @Override
    protected void initialize() {
        super.initialize();

        mAccounts = ((VRBrowserApplication)getContext().getApplicationContext()).getAccounts();
        if (ACCOUNTS_UI_ENABLED) {
            mAccounts.addAccountListener(mAccountListener);
            mAccounts.addSyncListener(mSyncListener);
        }

        mViewModel = new ViewModelProvider(
                (VRBrowserActivity)getContext(),
                ViewModelProvider.AndroidViewModelFactory.getInstance(((VRBrowserActivity) getContext()).getApplication()))
                .get(BookmarksViewModel.class);

        SessionStore.get().getBookmarkStore().addListener(this);

        updateUI();
    }

    @SuppressLint("ClickableViewAccessibility")
    public void updateUI() {
        removeAllViews();

        LayoutInflater inflater = LayoutInflater.from(getContext());

        // Inflate this data binding layout
        mBinding = DataBindingUtil.inflate(inflater, R.layout.bookmarks, this, true);
        mBinding.setLifecycleOwner((VRBrowserActivity)getContext());
        mBinding.setBookmarksViewModel(mViewModel);
        mBinding.setCallback(mBookmarksCallback);
        mBookmarkAdapter = new BookmarkAdapter(mBookmarkItemCallback, getContext());
        mBinding.bookmarksList.setAdapter(mBookmarkAdapter);
        mBinding.bookmarksList.setOnTouchListener((v, event) -> {
            v.requestFocusFromTouch();
            return false;
        });
        mBinding.bookmarksList.addOnScrollListener(mScrollListener);
        mBinding.bookmarksList.setHasFixedSize(true);
        mBinding.bookmarksList.setItemViewCacheSize(20);
        // Drawing Cache is deprecated in API level 28: https://developer.android.com/reference/android/view/View#getDrawingCache().
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            mBinding.bookmarksList.setDrawingCacheEnabled(true);
            mBinding.bookmarksList.setDrawingCacheQuality(View.DRAWING_CACHE_QUALITY_HIGH);
        }

        mLayoutManager = (LinearLayoutManager) mBinding.bookmarksList.getLayoutManager();

        mViewModel.setIsLoading(true);

        mBinding.setIsSignedIn(mAccounts.isSignedIn());
        boolean isSyncEnabled = mAccounts.isEngineEnabled(SyncEngine.Bookmarks.INSTANCE);
        mBinding.setIsSyncEnabled(isSyncEnabled);
        if (isSyncEnabled) {
            mBinding.setLastSync(mAccounts.lastSync());
            mBinding.setIsSyncing(mAccounts.isSyncing());
        }
        mViewModel.setIsNarrow(false);
        mBinding.setIsAccountsUIEnabled(ACCOUNTS_UI_ENABLED);
        mBinding.executePendingBindings();

        updateBookmarks();

        setOnTouchListener((v, event) -> {
            v.requestFocusFromTouch();
            return false;
        });
    }

    @Override
    public boolean supportsSearch() {
        return true;
    }

    public void onNewFolder(@NonNull View view) {
        view.requestFocusFromTouch();
        showNewFolderDialog();
    }

    @Override
    public void updateSearchFilter(String searchFilter) {
        setSearchFilter(searchFilter);

        if (mCachedBookmarkItems == null) {
            updateBookmarks();
        } else {
            showBookmarks(mCachedBookmarkItems);
        }
    }

    @Override
    public void onShow() {
        updateLayout();
        mBinding.bookmarksList.smoothScrollToPosition(0);
        if (mRootPanel != null) {
            mRootPanel.onViewUpdated(getContext().getString(R.string.bookmarks_title));
        }
    }

    @Override
    public void onDestroy() {
        SessionStore.get().getBookmarkStore().removeListener(this);

        mBinding.bookmarksList.removeOnScrollListener(mScrollListener);

        if (ACCOUNTS_UI_ENABLED) {
            mAccounts.removeAccountListener(mAccountListener);
            mAccounts.removeSyncListener(mSyncListener);
        }
    }

    private final BookmarkItemCallback mBookmarkItemCallback = new BookmarkItemCallback() {
        @Override
        public void onClick(@NonNull View view, @NonNull Bookmark item) {
            mBinding.bookmarksList.requestFocusFromTouch();

            Session session = SessionStore.get().getActiveSession();
            session.loadUri(item.getUrl());
        }

        @Override
        public void onDelete(@NonNull View view, @NonNull Bookmark item) {
            mBinding.bookmarksList.requestFocusFromTouch();

            if (item.getType() != Bookmark.Type.FOLDER) {
                SessionStore.get().getBookmarkStore().deleteBookmarkById(item.getGuid());
                return;
            }

            mWidgetManager.getFocusedWindow().showConfirmPrompt(
                    R.drawable.ic_icon_trash,
                    getContext().getString(R.string.bookmarks_delete_folder_title),
                    getContext().getString(R.string.bookmarks_delete_folder_body,
                            TextUtils.htmlEncode(item.getTitle() != null ? item.getTitle() : "")),
                    new String[]{
                            getContext().getString(R.string.cancel_button),
                            getContext().getString(R.string.delete_button)
                    },
                    (index, isChecked) -> {
                        if (index == PromptDialogWidget.POSITIVE) {
                            SessionStore.get().getBookmarkStore().deleteBookmarkById(item.getGuid());
                        }
                    });
        }

        @Override
        public void onMore(@NonNull View view, @NonNull Bookmark item) {
            mBinding.bookmarksList.requestFocusFromTouch();

            int rowPosition = mBookmarkAdapter.getItemPosition(item.getGuid());
            RecyclerView.ViewHolder row = mBinding.bookmarksList.findViewHolderForLayoutPosition(rowPosition);
            boolean isLastVisibleItem = false;
            if (mBinding.bookmarksList.getLayoutManager() instanceof LinearLayoutManager) {
                LinearLayoutManager layoutManager = (LinearLayoutManager) mBinding.bookmarksList.getLayoutManager();
                int lastItem = mBookmarkAdapter.getItemCount();
                if ((rowPosition == layoutManager.findLastVisibleItemPosition() || rowPosition == layoutManager.findLastCompletelyVisibleItemPosition() ||
                        rowPosition == layoutManager.findLastVisibleItemPosition()-1 || rowPosition == layoutManager.findLastCompletelyVisibleItemPosition()-1)
                        && rowPosition != lastItem) {
                    isLastVisibleItem = true;
                }
            }

            mBinding.getCallback().onShowContextMenu(
                    row.itemView,
                    item,
                    isLastVisibleItem);
        }

        @Override
        public void onFolderOpened(@NonNull Bookmark item) {
            int position = mBookmarkAdapter.getItemPosition(item.getGuid());
            mLayoutManager.scrollToPositionWithOffset(position, 20);
        }
    };

    private BookmarksCallback mBookmarksCallback = new BookmarksCallback() {

        @Override
        public void onSyncBookmarks(@NonNull View view) {
            view.requestFocusFromTouch();
            mAccounts.syncNowAsync(SyncReason.User.INSTANCE, false);
        }

        @Override
        public void onFxALogin(@NonNull View view) {
            view.requestFocusFromTouch();
            if (mAccounts.getAccountStatus() == Accounts.AccountStatus.SIGNED_IN) {
                mAccounts.logoutAsync();

            } else {
                CompletableFuture<String> result = mAccounts.authUrlAsync();
                if (result != null) {
                    result.thenAcceptAsync((url) -> {
                        if (url == null) {
                            mAccounts.logoutAsync();

                        } else {
                            mWidgetManager.openNewTabForeground(url);
                            Session currentSession = mWidgetManager.getFocusedWindow().getSession();
                            String sessionId = currentSession != null ? currentSession.getId() : null;

                            mAccounts.setOrigin(Accounts.LoginOrigin.BOOKMARKS, sessionId);

                            TelemetryService.Tabs.openedCounter(TelemetryService.Tabs.TabSource.FXA_LOGIN);
                        }

                    }, mUIThreadExecutor).exceptionally(throwable -> {
                        Log.d(LOGTAG, "Error getting the authentication URL: " + throwable.getLocalizedMessage());
                        throwable.printStackTrace();
                        return null;
                    });
                }
            }
        }

        @Override
        public void onFxASynSettings(@NonNull View view) {
            view.requestFocusFromTouch();
            mWidgetManager.getTray().showSettingsDialog(FXA);
        }

        @Override
        public void onShowContextMenu(@NonNull View view, Bookmark item, boolean isLastVisibleItem) {
            showContextMenu(
                    view,
                    new BookmarksContextMenuWidget(getContext(),
                            new BookmarksContextMenuWidget.LibraryContextMenuItem(
                                    item.getUrl(),
                                    item.getTitle(),
                                    item.getGuid(),
                                    item.getParentGuid()),
                            mWidgetManager.canOpenNewWindow()),
                    mCallback,
                    isLastVisibleItem);
        }

        @Override
        public void onHideContextMenu(@NonNull View view) {
            hideContextMenu();
        }
    };

    private SyncStatusObserver mSyncListener = new SyncStatusObserver() {
        @Override
        public void onStarted() {
            updateSyncBindings(true);
        }

        @Override
        public void onIdle() {
            updateSyncBindings(false);

            // This shouldn't be necessary but for some reason the buttons stays hovered after the sync.
            // I guess Android restoring it to the latest state (hovered) before being disabled
            // Probably an Android bindings bug.
            mBinding.bookmarksNarrow.syncButton.setHovered(false);
            mBinding.bookmarksWide.syncButton.setHovered(false);
        }

        @Override
        public void onError(@Nullable Exception e) {
            updateSyncBindings(false);
        }
    };

    private void updateSyncBindings(boolean isSyncing) {
        boolean isSyncEnabled = mAccounts.isEngineEnabled(SyncEngine.Bookmarks.INSTANCE);
        mBinding.setIsSyncEnabled(isSyncEnabled);
        if (isSyncEnabled) {
            mBinding.setIsSyncing(isSyncing);
            mBinding.setLastSync(mAccounts.lastSync());
        }
        mBinding.executePendingBindings();
    }

    private AccountObserver mAccountListener = new AccountObserver() {

        @Override
        public void onReady(@Nullable OAuthAccount oAuthAccount) {

        }

        @Override
        public void onAuthenticated(@NonNull OAuthAccount oAuthAccount, @NonNull AuthType authType) {
            mBinding.setIsSignedIn(true);
        }

        @Override
        public void onProfileUpdated(@NonNull Profile profile) {
        }

        @Override
        public void onLoggedOut() {
            mBinding.setIsSignedIn(false);
        }

        @Override
        public void onAuthenticationProblems() {
            mBinding.setIsSignedIn(false);
        }

        @Override
        public void onFlowError(@NotNull AuthFlowError authFlowError) {
            mBinding.setIsSignedIn(false);
        }
    };

    private void updateBookmarks() {
        SessionStore.get().getBookmarkStore().getTree(BookmarkRoot.Root.getId(), true).
                thenAcceptAsync(this::showBookmarks, mUIThreadExecutor).
                exceptionally(throwable -> {
                    Log.d(LOGTAG, "Error getting bookmarks: " + throwable.getLocalizedMessage());
                    throwable.printStackTrace();
                    return null;
        });
    }

    private List<BookmarkNode> filterBookmarks(List<BookmarkNode> bookmarks, String searchFilter) {
        if (bookmarks == null || bookmarks.isEmpty()) {
            return Collections.emptyList();
        }

        List<BookmarkNode> filteredList = new ArrayList<>();
        for (BookmarkNode bookmark : bookmarks) {
            if (bookmark.getType() == BookmarkNodeType.FOLDER) {
                filteredList.addAll(filterBookmarks(bookmark.getChildren(), searchFilter));
            } else if (bookmark.getType() == BookmarkNodeType.ITEM &&
                    ((bookmark.getTitle() != null && bookmark.getTitle().toLowerCase().contains(searchFilter)) ||
                            (bookmark.getUrl() != null && bookmark.getUrl().toLowerCase().contains(searchFilter)))) {
                filteredList.add(bookmark);
            }
        }
        return filteredList;
    }

    private void showBookmarks(List<BookmarkNode> aBookmarks) {
        mCachedBookmarkItems = aBookmarks;

        if (aBookmarks == null || aBookmarks.isEmpty()) {
            mViewModel.setIsEmpty(true);
            mViewModel.setIsLoading(false);

        } else {
            mViewModel.setIsEmpty(false);
            mViewModel.setIsLoading(false);

            // Search by filtering the cached list.
            if (getSearchFilter().isEmpty()) {
                mBookmarkAdapter.setBookmarkList(aBookmarks);
            } else {
                List<BookmarkNode> filteredBookmarks = filterBookmarks(aBookmarks, getSearchFilter().toLowerCase());
                mBookmarkAdapter.setBookmarkList(filteredBookmarks);
            }
        }

        mBinding.executePendingBindings();

        if (mScrollToNewFolderOnNextRefresh && mBookmarkAdapter.itemCount() > 0) {
            mScrollToNewFolderOnNextRefresh = false;
            mBookmarkAdapter.expandFolder(BookmarkRoot.Mobile.getId());
            int position = mBookmarkAdapter.getItemPosition(BookmarkRoot.Mobile.getId()) + 1;
            mLayoutManager.scrollToPositionWithOffset(Math.min(position, mBookmarkAdapter.itemCount() - 1), 20);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);

        updateLayout();
    }

    @Override
    protected void updateLayout() {
        post(() -> {
            double width = Math.ceil(getWidth()/getContext().getResources().getDisplayMetrics().density);
            boolean isNarrow = width < SettingsStore.WINDOW_WIDTH_DEFAULT;

            if (isNarrow != mViewModel.getIsNarrow().getValue().get()) {
                mBookmarkAdapter.setNarrow(isNarrow);

                mViewModel.setIsNarrow(isNarrow);
                mBinding.executePendingBindings();

                mViewModel.setIsNarrow(isNarrow);
                mBinding.executePendingBindings();

                requestLayout();
            }
        });
    }

    private LibraryContextMenuCallback mCallback = new LibraryContextMenuCallback() {
        @Override
        public void onOpenInNewWindowClick(LibraryContextMenuWidget.LibraryContextMenuItem item) {
            mWidgetManager.openNewWindow(item.getUrl());
            hideContextMenu();
        }

        @Override
        public void onOpenInNewTabClick(LibraryContextMenuWidget.LibraryContextMenuItem item) {
            mWidgetManager.openNewTabForeground(item.getUrl());
            TelemetryService.Tabs.openedCounter(TelemetryService.Tabs.TabSource.BOOKMARKS);
            hideContextMenu();
        }

        @Override
        public void onEditClick(LibraryContextMenuWidget.LibraryContextMenuItem item) {
            hideContextMenu();
            if (item.getGuid() == null || item.getParentGuid() == null || isEditDialogBusy()) {
                return;
            }
            mLoadingFolderTargets = true;
            SessionStore.get().getBookmarkStore().getFolderTargets().thenAcceptAsync(targets -> {
                mLoadingFolderTargets = false;
                showEditDialog(item, targets);
            }, mUIThreadExecutor).exceptionally(throwable -> {
                mLoadingFolderTargets = false;
                Log.e(LOGTAG, "Error getting the bookmark folders: " + throwable.getLocalizedMessage());
                return null;
            });
        }
    };

    private boolean isEditDialogBusy() {
        return mLoadingFolderTargets || (mEditDialog != null && !mEditDialog.isReleased());
    }

    private void showEditDialog(LibraryContextMenuWidget.LibraryContextMenuItem item, List<FolderTarget> targets) {
        String guid = item.getGuid();
        String originalTitle = item.getTitle() != null ? item.getTitle().trim() : "";
        String originalUrl = item.getUrl().trim();
        String originalParent = item.getParentGuid();
        EditBookmarkDialogWidget dialog = new EditBookmarkDialogWidget(getContext());
        dialog.setup(item.getTitle() != null ? item.getTitle() : "", item.getUrl(), originalParent, targets,
                new EditBookmarkDialogWidget.Delegate() {
                    @Override
                    public void onSaved(@NonNull String title, @NonNull String url, @NonNull String folderGuid) {
                        mEditDialog = null;
                        // Only the fields the user changed are sent to the store.
                        String newTitle = title.equals(originalTitle) ? null : title;
                        String newUrl = url.equals(originalUrl) ? null : url;
                        String newParent = folderGuid.equals(originalParent) ? null : folderGuid;
                        if (newTitle != null || newUrl != null || newParent != null) {
                            SessionStore.get().getBookmarkStore().updateBookmark(guid, newTitle, newUrl, newParent)
                                    .thenAccept(ok -> {
                                        if (!ok) {
                                            Log.e(LOGTAG, "The bookmark could not be updated");
                                        }
                                    });
                        }
                        dialog.releaseWidget();
                    }

                    @Override
                    public void onCancelled() {
                        mEditDialog = null;
                        dialog.releaseWidget();
                    }
                });
        mEditDialog = dialog;
        dialog.show(UIWidget.REQUEST_FOCUS);
    }

    private void showNewFolderDialog() {
        if (isDialogBusy()) {
            return;
        }
        TextPromptWidget dialog = new TextPromptWidget(getContext());
        dialog.getPlacement().parentHandle = mWidgetManager.getFocusedWindow().getHandle();
        dialog.getPlacement().parentAnchorY = 0.0f;
        dialog.getPlacement().translationY = WidgetPlacement.unitFromMeters(getContext(), R.dimen.js_prompt_y_distance);
        dialog.getPlacement().width = WidgetPlacement.dpDimension(getContext(), R.dimen.bookmarks_new_folder_prompt_width);
        dialog.setTitle(getContext().getString(R.string.bookmarks_new_folder_title));
        dialog.setMessage(getContext().getString(R.string.bookmarks_new_folder_message));
        // The layout is shared with the web content prompts, so the spacing is only set here.
        View message = dialog.findViewById(R.id.textMessage);
        message.setPadding(message.getPaddingLeft(),
                getResources().getDimensionPixelSize(R.dimen.bookmarks_new_folder_message_padding_top),
                message.getPaddingRight(), message.getPaddingBottom());
        dialog.setPromptDelegate(new TextPromptWidget.TextPromptDelegate() {
            @Override
            public void confirm(String name) {
                mScrollToNewFolderOnNextRefresh = true;
                SessionStore.get().getBookmarkStore().addFolder(name);
                dialog.post(dialog::releaseWidget);
            }

            @Override
            public void dismiss() {
                dialog.releaseWidget();
            }
        });
        mActiveDialog = dialog;
        dialog.show(UIWidget.REQUEST_FOCUS);
    }

    private boolean isDialogBusy() {
        return mActiveDialog != null && mActiveDialog.isVisible();
    }

    // BookmarksStore.BookmarksViewListener

    @Override
    public void onBookmarksUpdated() {
        updateBookmarks();
    }

    @Override
    public void onBookmarkAdded() {
        updateBookmarks();
    }
}
