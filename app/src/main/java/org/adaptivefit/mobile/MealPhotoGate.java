package org.adaptivefit.mobile;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;

final class MealPhotoGate {
    private static final String MEDIA = "com.android.providers.media.documents";
    private static final String STORAGE = "com.android.externalstorage.documents";

    private MealPhotoGate() {}

    static Intent photoPicker() {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY, true);
    }

    static MealPhotoImage readLocal(Context context, Uri uri, Read read) throws IOException {
        read.check();
        if (uri == null || !"content".equals(uri.getScheme()) || uri.getQuery() != null
                || uri.getFragment() != null || !known(uri.getAuthority())) throw new IOException();
        String authority = uri.getAuthority();
        ProviderInfo provider = context.getPackageManager().resolveContentProvider(authority, 0);
        boolean system = provider != null && provider.applicationInfo != null
                && (provider.applicationInfo.flags & (ApplicationInfo.FLAG_SYSTEM
                | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        if (!system || !trustedPackage(authority, provider.packageName)
                || !DocumentsContract.isDocumentUri(context, uri)
                || uri.getPathSegments().size() != 2
                || !"document".equals(uri.getPathSegments().get(0))) throw new IOException();
        String documentId = DocumentsContract.getDocumentId(uri);
        if (!localId(authority, documentId)) throw new IOException();
        var resolver = context.getContentResolver();
        return readLocal(new DocumentOrigin(authority, provider.packageName, system, true, documentId), read, signal -> {
            try (Cursor row = resolver.query(uri,
                    new String[]{Document.COLUMN_FLAGS, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE},
                    null, null, null, signal)) {
                if (row == null || !row.moveToFirst() || row.isNull(0) || row.isNull(1)) return null;
                int blockedFlags = Document.FLAG_VIRTUAL_DOCUMENT;
                if (Build.VERSION.SDK_INT >= 29) blockedFlags |= Document.FLAG_PARTIAL;
                long size = row.isNull(2) ? -1 : row.getLong(2);
                return new Metadata(row.getString(1), (row.getInt(0) & blockedFlags) != 0, size);
            }
        }, signal -> {
            AssetFileDescriptor file = resolver.openAssetFileDescriptor(uri, "r", signal);
            if (file == null) throw new IOException();
            try {
                signal.throwIfCanceled();
                return file.createInputStream();
            } catch (IOException | RuntimeException failed) {
                try { file.close(); } catch (IOException closeFailed) { failed.addSuppressed(closeFailed); }
                throw failed;
            }
        });
    }

    record DocumentOrigin(String authority, String provider, boolean system, boolean document, String id) {}
    record Metadata(String mime, boolean incomplete, long size) {}
    interface Inspect { Metadata get(CancellationSignal signal) throws IOException; }
    interface Stream { InputStream open(CancellationSignal signal) throws IOException; }

    static MealPhotoImage readLocal(DocumentOrigin origin, Read read, Inspect inspect, Stream source) throws IOException {
        if (!origin.system() || !origin.document() || !trustedPackage(origin.authority(), origin.provider())
                || !localId(origin.authority(), origin.id())) throw new IOException();
        read.check();
        Metadata metadata = inspect.get(read.signal);
        if (metadata == null || metadata.incomplete() || !metadata.mime().startsWith("image/")
                || metadata.size() > MealPhotoImage.MAX_SOURCE) throw new IOException();
        InputStream stream = read.open(source);
        try {
            MealPhotoImage result = MealPhotoImage.document(stream, read::current);
            if (read.current()) return result;
            result.close();
            throw new InterruptedIOException();
        } finally {
            read.close(stream);
        }
    }

    /** One selection owns its signal and stream, including when a provider returns after cancellation. */
    static final class Read {
        private final CancellationSignal signal = new CancellationSignal();
        private volatile boolean cancelled;
        private InputStream active;

        private boolean current() { return !cancelled; }

        private void check() throws InterruptedIOException {
            if (!current()) throw new InterruptedIOException();
        }

        private InputStream open(Stream source) throws IOException {
            check();
            InputStream stream = source.open(signal);
            if (stream == null) throw new IOException();
            synchronized (this) {
                if (!cancelled) {
                    active = stream;
                    return stream;
                }
            }
            closeStream(stream);
            throw new InterruptedIOException();
        }

        void cancel() {
            InputStream stream;
            synchronized (this) {
                if (cancelled) return;
                cancelled = true;
                stream = active;
                active = null;
            }
            closeStream(stream);
            signal.cancel();
        }

        private void close(InputStream stream) {
            synchronized (this) {
                if (active != stream) return;
                active = null;
            }
            closeStream(stream);
        }

        private static void closeStream(InputStream stream) {
            if (stream == null) return;
            try {
                stream.close();
            } catch (IOException ignored) {
                // This selection no longer owns a readable stream.
            }
        }
    }

    static boolean known(String authority) {
        return MEDIA.equals(authority) || STORAGE.equals(authority);
    }

    static boolean trustedPackage(String authority, String provider) {
        if (STORAGE.equals(authority)) return "com.android.externalstorage".equals(provider);
        if (!MEDIA.equals(authority)) return false;
        return "com.android.providers.media".equals(provider)
                || "com.android.providers.media.module".equals(provider)
                || "com.google.android.providers.media.module".equals(provider);
    }

    static boolean localId(String authority, String documentId) {
        if (MEDIA.equals(authority)) return documentId.matches("image:[0-9]+");
        if (!STORAGE.equals(authority) || !documentId.matches("(primary|home|[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}):.+")) {
            return false;
        }
        String path = documentId.substring(documentId.indexOf(':') + 1);
        for (String component : path.split("/", -1)) {
            if (component.isEmpty() || component.equals(".") || component.equals("..")) return false;
        }
        return true;
    }
}
