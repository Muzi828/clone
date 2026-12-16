package com.lody.virtual.client.hook.providers;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Bundle;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.os.VUserHandle;

import java.lang.reflect.Method;

/** Fail closed: never delegates data operations to the phone's media/document provider. */
final class SelectedPhotoProviderHook extends ProviderHook {
    private final boolean media;

    SelectedPhotoProviderHook(Object base, boolean media) {
        super(base);
        this.media = media;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object... args) throws Throwable {
        String name = method.getName();
        if ("asBinder".equals(name)) return method.invoke(mBase, args);
        if ("toString".equals(name)) return "CloneBoxSelectedPhotoProvider";
        if ("hashCode".equals(name)) return System.identityHashCode(proxy);
        if ("equals".equals(name)) return proxy == args[0];
        if (!media) throw new SecurityException("This clone can access only its selected photos");
        int uriIndex = -1;
        if (args != null) for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof Uri) { uriIndex = i; break; }
        }
        Uri uri = uriIndex < 0 ? null : (Uri) args[uriIndex];
        Context context = VirtualCore.get().getContext();
        int userId = VUserHandle.myUserId();
        if ("query".equals(name)) {
            String[] projection = null;
            String selection = null;
            String[] selectionArgs = null;
            if (uriIndex >= 0 && uriIndex + 1 < args.length && args[uriIndex + 1] instanceof String[]) {
                projection = (String[]) args[uriIndex + 1];
            }
            for (Object arg : args) if (arg instanceof Bundle) {
                Bundle queryArgs = (Bundle) arg;
                selection = queryArgs.getString(QUERY_ARG_SQL_SELECTION);
                selectionArgs = queryArgs.getStringArray(QUERY_ARG_SQL_SELECTION_ARGS);
            }
            return SelectedPhotoAccess.query(context, userId, uri, projection, selection, selectionArgs);
        }
        if ("getType".equals(name)) return SelectedPhotoAccess.mime(SelectedPhotoAccess.resolve(context, userId, uri));
        if ("getTypeAsync".equals(name) || "getTypeAnonymousAsync".equals(name) ||
                "canonicalizeAsync".equals(name) || "uncanonicalizeAsync".equals(name)) {
            Bundle result = new Bundle();
            try {
                java.io.File file = SelectedPhotoAccess.resolve(context, userId, uri);
                if (name.startsWith("getType")) result.putString("result", SelectedPhotoAccess.mime(file));
                else result.putParcelable("result", uri);
            } catch (java.io.FileNotFoundException ignored) { /* Callback with null, never a real-provider fallback. */ }
            for (Object arg : args) {
                if (arg != null && "android.os.RemoteCallback".equals(arg.getClass().getName())) {
                    arg.getClass().getMethod("sendResult", Bundle.class).invoke(arg, result);
                    return null;
                }
            }
            throw new SecurityException("Missing result callback");
        }
        if ("getStreamTypes".equals(name)) {
            return new String[]{SelectedPhotoAccess.mime(SelectedPhotoAccess.resolve(context, userId, uri))};
        }
        if ("canonicalize".equals(name) || "uncanonicalize".equals(name)) {
            SelectedPhotoAccess.resolve(context, userId, uri);
            return uri;
        }
        if ("openFile".equals(name) || "openAssetFile".equals(name) || "openTypedAssetFile".equals(name)) {
            if (!"openTypedAssetFile".equals(name)) {
                String mode = uriIndex >= 0 && uriIndex + 1 < args.length ? String.valueOf(args[uriIndex + 1]) : "";
                if (!"r".equals(mode)) throw new SecurityException("Selected photos are read-only");
            }
            android.os.ParcelFileDescriptor descriptor = SelectedPhotoAccess.open(context, userId, uri);
            return "openFile".equals(name) ? descriptor : new AssetFileDescriptor(descriptor, 0, AssetFileDescriptor.UNKNOWN_LENGTH);
        }
        // No call(), applyBatch(), mutation, canonicalization, thumbnail or cloud-media escape.
        throw new SecurityException("Unsupported selected-photo operation: " + name);
    }
}
