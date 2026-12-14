package org.adaptivefit.mobile;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.IOException;
import java.io.InputStream;

final class MealPhotoGate {
    private static final String MEDIA = "com.android.providers.media.documents";
    private static final String STORAGE = "com.android.externalstorage.documents";

    private MealPhotoGate() {}

    static Intent photoPicker() {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY, true);
    }

    static MealPhotoImage readLocal(Context context, Uri uri) throws IOException {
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
        return readLocal(new DocumentOrigin(authority, provider.packageName, system, true, documentId), () -> {
            try (Cursor row = context.getContentResolver().query(uri,
                    new String[]{Document.COLUMN_FLAGS, Document.COLUMN_MIME_TYPE}, null, null, null)) {
                if (row == null || !row.moveToFirst() || row.isNull(0) || row.isNull(1)) return null;
                return new Metadata(row.getString(1), (row.getInt(0) & Document.FLAG_VIRTUAL_DOCUMENT) != 0);
            }
        }, () -> context.getContentResolver().openInputStream(uri));
    }

    record DocumentOrigin(String authority, String provider, boolean system, boolean document, String id) {}
    record Metadata(String mime, boolean virtual) {}
    interface Inspect { Metadata get() throws IOException; }
    interface Stream { InputStream open() throws IOException; }

    static MealPhotoImage readLocal(DocumentOrigin origin, Inspect inspect, Stream source) throws IOException {
        if (!origin.system() || !origin.document() || !trustedPackage(origin.authority(), origin.provider())
                || !localId(origin.authority(), origin.id())) throw new IOException();
        Metadata metadata = inspect.get();
        if (metadata == null || metadata.virtual() || !metadata.mime().startsWith("image/")) throw new IOException();
        try (InputStream stream = source.open()) {
            if (stream == null) throw new IOException();
            return MealPhotoImage.document(stream);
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
        return STORAGE.equals(authority) && documentId.matches("(primary|[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}):.+");
    }
}
