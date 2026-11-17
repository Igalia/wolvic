package com.igalia.wolvic.ui.widgets.menus.library;

import android.content.Context;

import com.igalia.wolvic.R;
import com.igalia.wolvic.browser.BookmarksStore;

import java.util.EnumSet;

public class BookmarksContextMenuWidget extends LibraryContextMenuWidget {

    public BookmarksContextMenuWidget(Context aContext, LibraryContextMenuItem item, boolean canOpenWindows) {
        super(aContext, item, getAdditionalActions(item, canOpenWindows));
    }

    private static EnumSet<LibraryContextMenuWidget.Action> getAdditionalActions(LibraryContextMenuItem item, boolean canOpenWindows) {
        EnumSet<Action> additionalActions = EnumSet.of(Action.IS_BOOKMARKED);
        if (canOpenWindows)
            additionalActions.add(Action.OPEN_WINDOW);
        if (item.getGuid() != null && BookmarksStore.isEditable(item.getGuid()))
            additionalActions.add(Action.EDIT);
        return additionalActions;
    }

    @Override
    protected void setupCustomMenuItems(EnumSet<Action> additionalActions) {
        if (additionalActions.contains(Action.EDIT)) {
            mItems.add(new MenuItem(getContext().getString(
                    R.string.bookmarks_context_menu_edit),
                    R.drawable.ic_icon_edit,
                    () -> mItemDelegate.ifPresent(delegate -> delegate.onEditClick(mItem))));
        }
    }

}
