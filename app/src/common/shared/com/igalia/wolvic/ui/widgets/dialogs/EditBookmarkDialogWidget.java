/* -*- Mode: Java; c-basic-offset: 4; tab-width: 4; indent-tabs-mode: nil; -*-
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package com.igalia.wolvic.ui.widgets.dialogs;

import android.content.Context;
import android.content.res.Configuration;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.inputmethod.EditorInfo;

import androidx.annotation.NonNull;
import androidx.databinding.DataBindingUtil;

import com.igalia.wolvic.R;
import com.igalia.wolvic.audio.AudioEngine;
import com.igalia.wolvic.browser.FolderTarget;
import com.igalia.wolvic.browser.api.WSession;
import com.igalia.wolvic.databinding.EditBookmarkDialogBinding;
import com.igalia.wolvic.ui.widgets.WidgetPlacement;
import com.igalia.wolvic.ui.widgets.prompts.ChoicePromptWidget;

import java.util.Collections;
import java.util.List;

/**
 * A dialog to edit a bookmark: a title field, a URL field and a folder field, with Cancel / Save
 * buttons. Tapping the folder field shows the list of folders in a ChoicePromptWidget, the widget
 * used for the select elements of web pages, because pop-up windows, as the one of a Spinner, are
 * not shown over a widget. Save is only enabled while the trimmed title and URL are not empty.
 * The text fields get the VR keyboard through the regular focus handling, as any other EditText.
 */
public class EditBookmarkDialogWidget extends UIDialog {

    public interface Delegate {
        void onSaved(@NonNull String title, @NonNull String url, @NonNull String folderGuid);
        default void onCancelled() {}
    }

    // Indentation added per folder level in the list of folders (two en spaces).
    private static final String INDENT = "  ";

    private EditBookmarkDialogBinding mBinding;
    private AudioEngine mAudio;
    private Delegate mEditDelegate;
    private String mTitle = "";
    private String mUrl = "";
    private List<FolderTarget> mTargets = Collections.emptyList();
    private int mSelectedFolder = 0;
    // Set by the first terminal callback (save or cancel); later ones are ignored until setup().
    private boolean mFinished = false;

    public EditBookmarkDialogWidget(Context aContext) {
        super(aContext);
        mAudio = AudioEngine.fromContext(aContext);
        updateUI();
    }

    private void updateUI() {
        removeAllViews();

        LayoutInflater inflater = LayoutInflater.from(getContext());
        mBinding = DataBindingUtil.inflate(inflater, R.layout.edit_bookmark_dialog, this, true);

        mBinding.titleInput.setText(mTitle);
        mBinding.urlInput.setText(mUrl);
        setupFolderButton();
        updateSaveButton();

        mBinding.titleInput.addTextChangedListener(new SimpleTextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                mTitle = s.toString();
                updateSaveButton();
            }
        });
        mBinding.urlInput.addTextChangedListener(new SimpleTextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                mUrl = s.toString();
                updateSaveButton();
            }
        });
        mBinding.titleInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_NEXT || actionId == EditorInfo.IME_ACTION_DONE) {
                mBinding.urlInput.requestFocus();
                return true;
            }
            return false;
        });
        mBinding.urlInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                if (mBinding.saveButton.isEnabled()) {
                    save();
                }
                return true;
            }
            return false;
        });

        mBinding.cancelButton.setOnClickListener(v -> {
            if (mAudio != null) {
                mAudio.playSound(AudioEngine.Sound.CLICK);
            }
            onDismiss();
        });
        mBinding.saveButton.setOnClickListener(v -> {
            if (mAudio != null) {
                mAudio.playSound(AudioEngine.Sound.CLICK);
            }
            save();
        });
    }

    private String folderLabel(FolderTarget target) {
        StringBuilder label = new StringBuilder();
        for (int i = 0; i < target.getLevel(); i++) {
            label.append(INDENT);
        }
        return label.append(target.getTitle()).toString();
    }

    private void setupFolderButton() {
        mBinding.folderButton.setOnClickListener(v -> {
            if (mAudio != null) {
                mAudio.playSound(AudioEngine.Sound.CLICK);
            }
            showFolderChoices();
        });
        updateFolderButton();
    }

    private void updateFolderButton() {
        if (mSelectedFolder >= 0 && mSelectedFolder < mTargets.size()) {
            mBinding.folderButton.setText(mTargets.get(mSelectedFolder).getTitle());
        } else {
            mBinding.folderButton.setText("");
        }
    }

    private void showFolderChoices() {
        if (mTargets.isEmpty()) {
            return;
        }
        WSession.PromptDelegate.ChoicePrompt.Choice[] choices =
                new WSession.PromptDelegate.ChoicePrompt.Choice[mTargets.size()];
        for (int i = 0; i < choices.length; i++) {
            choices[i] = new FolderChoice(mTargets.get(i).getGuid(), folderLabel(mTargets.get(i)), i == mSelectedFolder);
        }

        ChoicePromptWidget prompt = new ChoicePromptWidget(getContext());
        WidgetPlacement placement = prompt.getPlacement();
        placement.parentHandle = mWidgetPlacement.parentHandle;
        placement.parentAnchorX = mWidgetPlacement.parentAnchorX;
        placement.parentAnchorY = mWidgetPlacement.parentAnchorY;
        placement.anchorX = mWidgetPlacement.anchorX;
        placement.anchorY = mWidgetPlacement.anchorY;
        placement.translationY = mWidgetPlacement.translationY;
        placement.translationZ = mWidgetPlacement.translationZ;
        prompt.setTitle(getContext().getString(R.string.bookmarks_edit_folder_label));
        prompt.setMessage(null);
        prompt.setChoices(choices);
        prompt.setMenuType(WSession.PromptDelegate.ChoicePrompt.Type.SINGLE);
        prompt.setPromptDelegate(new ChoicePromptWidget.ChoicePromptDelegate() {
            @Override
            public void confirm(String[] ids) {
                for (int i = 0; i < mTargets.size(); i++) {
                    if (ids.length > 0 && mTargets.get(i).getGuid().equals(ids[0])) {
                        mSelectedFolder = i;
                        break;
                    }
                }
                updateFolderButton();
                updateSaveButton();
                // The prompt hides itself right after this call.
                prompt.post(prompt::releaseWidget);
            }

            @Override
            public void dismiss() {
                prompt.post(prompt::releaseWidget);
            }
        });
        // This dialog is hidden while the prompt is shown, and shown again when it is hidden.
        prompt.show(REQUEST_FOCUS);
    }

    private static class FolderChoice implements WSession.PromptDelegate.ChoicePrompt.Choice {
        private final String mId;
        private final String mLabel;
        private final boolean mSelected;

        FolderChoice(String id, String label, boolean selected) {
            mId = id;
            mLabel = label;
            mSelected = selected;
        }

        @Override
        public boolean disabled() {
            return false;
        }

        @Override
        public String icon() {
            return null;
        }

        @NonNull
        @Override
        public String id() {
            return mId;
        }

        @Override
        public WSession.PromptDelegate.ChoicePrompt.Choice[] items() {
            return null;
        }

        @NonNull
        @Override
        public String label() {
            return mLabel;
        }

        @Override
        public boolean selected() {
            return mSelected;
        }

        @Override
        public boolean separator() {
            return false;
        }
    }

    private void updateSaveButton() {
        mBinding.saveButton.setEnabled(!mTitle.trim().isEmpty() && !mUrl.trim().isEmpty()
                && mSelectedFolder >= 0 && mSelectedFolder < mTargets.size());
    }

    private void save() {
        if (mFinished || !mBinding.saveButton.isEnabled()) {
            return;
        }
        mFinished = true;
        // Not through onDismiss(): that one reports a cancellation.
        hide(REMOVE_WIDGET);
        if (mEditDelegate != null) {
            mEditDelegate.onSaved(mTitle.trim(), mUrl.trim(), mTargets.get(mSelectedFolder).getGuid());
        }
    }

    /**
     * Configures the dialog. Call it before show(). The folder starts on the target whose GUID
     * is currentFolderGuid.
     */
    public void setup(@NonNull String title, @NonNull String url, @NonNull String currentFolderGuid,
                      @NonNull List<FolderTarget> targets, @NonNull Delegate delegate) {
        mTitle = title;
        mUrl = url;
        mTargets = targets;
        mSelectedFolder = 0;
        for (int i = 0; i < targets.size(); i++) {
            if (targets.get(i).getGuid().equals(currentFolderGuid)) {
                mSelectedFolder = i;
                break;
            }
        }
        mEditDelegate = delegate;
        mFinished = false;

        mBinding.titleInput.setText(mTitle);
        mBinding.urlInput.setText(mUrl);
        setupFolderButton();
        updateSaveButton();
    }

    @Override
    protected void onDismiss() {
        if (mFinished) {
            return;
        }
        mFinished = true;
        hide(REMOVE_WIDGET);
        if (mEditDelegate != null) {
            mEditDelegate.onCancelled();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateUI();
    }

    @Override
    protected void initializeWidgetPlacement(WidgetPlacement aPlacement) {
        // Same placement as PromptDialogWidget, but taller.
        aPlacement.visible = false;
        aPlacement.width = WidgetPlacement.dpDimension(getContext(), R.dimen.prompt_dialog_width);
        aPlacement.height = WidgetPlacement.dpDimension(getContext(), R.dimen.edit_bookmark_dialog_height);
        aPlacement.anchorX = 0.5f;
        aPlacement.anchorY = 0.5f;
        aPlacement.parentAnchorY = 0.0f;
        aPlacement.parentAnchorX = 0.5f;
        aPlacement.translationY = WidgetPlacement.unitFromMeters(getContext(), R.dimen.settings_world_y) -
                WidgetPlacement.unitFromMeters(getContext(), R.dimen.window_world_y);
        updatePlacementTranslationZ();
    }

    @Override
    public void updatePlacementTranslationZ() {
        getPlacement().translationZ = WidgetPlacement.unitFromMeters(getContext(), R.dimen.tray_world_z) -
                WidgetPlacement.getWindowWorldZMeters(getContext());
    }

    @Override
    public void show(@ShowFlags int aShowFlags) {
        mWidgetPlacement.parentHandle = mWidgetManager.getFocusedWindow().getHandle();

        super.show(aShowFlags);

        // Focusing the field is what makes the keyboard widget attach to it. Posted after the
        // focus request of UIWidget.show() so that the field ends up with the focus.
        post(() -> {
            mBinding.titleInput.requestFocus();
            mBinding.titleInput.selectAll();
        });
    }

    private abstract static class SimpleTextWatcher implements TextWatcher {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
        }
    }
}
