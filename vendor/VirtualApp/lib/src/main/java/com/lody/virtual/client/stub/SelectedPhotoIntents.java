package com.lody.virtual.client.stub;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

/** Known system gallery/document entry points must not escape the selected-photo list. */
public final class SelectedPhotoIntents {
    private SelectedPhotoIntents() { }

    private static Intent actual(Intent source) {
        Intent target = source;
        for (int depth = 0; depth < 8 && target != null; depth++) {
            if (Intent.ACTION_CHOOSER.equals(target.getAction())) {
                Intent nested = target.getParcelableExtra(Intent.EXTRA_INTENT);
                if (nested == null) return target;
                target = nested;
            } else if (target.getSelector() != null) target = target.getSelector();
            else return target;
        }
        return target;
    }

    public static boolean isPicker(Intent source) {
        Intent intent = actual(source);
        if (intent == null) return false;
        String action = intent.getAction();
        return Intent.ACTION_GET_CONTENT.equals(action) || Intent.ACTION_OPEN_DOCUMENT.equals(action) ||
                Intent.ACTION_PICK.equals(action) || "android.provider.action.PICK_IMAGES".equals(action) ||
                "android.provider.action.GET_CONTENT".equals(action) ||
                "androidx.activity.result.contract.action.PICK_IMAGES".equals(action);
    }

    public static boolean isBlocked(Intent source) {
        Intent intent = actual(source);
        if (intent == null) return true;
        if (Intent.ACTION_OPEN_DOCUMENT_TREE.equals(intent.getAction())) return true;
        Uri uri = intent.getData();
        return Intent.ACTION_VIEW.equals(intent.getAction()) && uri != null &&
                ("content".equals(uri.getScheme()) || "file".equals(uri.getScheme()));
    }

    public static Intent picker(Context context, Intent source, int userId) {
        Intent actual = actual(source);
        Intent result = new Intent(context, SelectedPhotoPickerActivity.class);
        result.putExtra("clone_user", userId);
        result.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, actual != null &&
                actual.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
        if (actual != null) result.putExtra("requested_mime", actual.getType());
        // Do not carry arbitrary URIs, ClipData, grants, initial intents or components.
        return result;
    }
}
