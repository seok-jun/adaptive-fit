package org.adaptivefit.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.time.LocalDate;
import java.util.Arrays;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;

final class MealPhotoQuota implements AutoCloseable {
    private static final String DATABASE = "meal-photo-quota.sqlite";
    private static final String KEY_ALIAS = "adaptivefit_meal_photo_hmac_v1";
    private static final String ANDROID_KEY_STORE = "AndroidKeyStore";
    private static final String ALGORITHM = "HmacSHA256";
    private static final Object INITIALIZE = new Object();
    private static final int LIMIT = 10;

    enum Status { AVAILABLE, DUPLICATE, LIMIT, UNAVAILABLE }

    interface Ledger {
        Status claim(LocalDate date);
    }

    interface Keys {
        Key access(boolean ledgerExists) throws GeneralSecurityException, IOException;
    }

    private final SQLiteDatabase database;
    private final String token;

    private MealPhotoQuota(SQLiteDatabase database, String token) {
        this.database = database;
        this.token = token;
    }

    static MealPhotoQuota open(Context context, byte[] fingerprint) throws IOException {
        return open(new File(context.getNoBackupFilesDir(), DATABASE), fingerprint, MealPhotoQuota::deviceKey);
    }

    static MealPhotoQuota open(File path, byte[] fingerprint, Keys keys) throws IOException {
        if (fingerprint.length != 32) throw new IOException();
        synchronized (INITIALIZE) {
            SQLiteDatabase database = null;
            try {
                Mac mac = Mac.getInstance(ALGORITHM);
                // A missing key for an existing ledger cannot be repaired by generating a new identity.
                mac.init(keys.access(path.exists()));
                byte[] hmac = mac.doFinal(fingerprint);
                String token = hex(hmac);
                Arrays.fill(hmac, (byte) 0);
                // Keep the ledger on corruption so a later attempt cannot recreate an empty quota.
                database = SQLiteDatabase.openOrCreateDatabase(path.getPath(), null, ignored -> {});
                database.execSQL("PRAGMA synchronous=FULL");
                database.execSQL("CREATE TABLE IF NOT EXISTS claims (photo TEXT PRIMARY KEY NOT NULL, day TEXT NOT NULL)");
                database.execSQL("CREATE INDEX IF NOT EXISTS claims_day ON claims(day)");
                return new MealPhotoQuota(database, token);
            } catch (GeneralSecurityException | IOException | RuntimeException inaccessible) {
                if (database != null) database.close();
                throw new IOException();
            }
        }
    }

    private static Key deviceKey(boolean ledgerExists) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(ANDROID_KEY_STORE);
        store.load(null);
        Key key = store.getKey(KEY_ALIAS, null);
        if (key != null) return key;
        if (ledgerExists) throw new GeneralSecurityException();
        KeyGenerator generator = KeyGenerator.getInstance(ALGORITHM, ANDROID_KEY_STORE);
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY).setKeySize(256).build());
        return generator.generateKey();
    }

    Status check(LocalDate date) {
        try {
            return status(date);
        } catch (RuntimeException inaccessible) {
            return Status.UNAVAILABLE;
        }
    }

    Status claim(LocalDate date) {
        try {
            database.beginTransaction();
            try {
                Status status = status(date);
                if (status == Status.AVAILABLE) {
                    database.execSQL("INSERT INTO claims(photo, day) VALUES(?, ?)", new Object[]{token, date.toString()});
                    database.setTransactionSuccessful();
                }
                return status;
            } finally {
                database.endTransaction();
            }
        } catch (RuntimeException inaccessible) {
            return Status.UNAVAILABLE;
        }
    }

    private Status status(LocalDate date) {
        try (Cursor duplicate = database.rawQuery("SELECT 1 FROM claims WHERE photo=?", new String[]{token})) {
            if (duplicate.moveToFirst()) return Status.DUPLICATE;
        }
        try (Cursor total = database.rawQuery("SELECT count(*) FROM claims WHERE day=?", new String[]{date.toString()})) {
            if (!total.moveToFirst()) return Status.UNAVAILABLE;
            return total.getLong(0) >= LIMIT ? Status.LIMIT : Status.AVAILABLE;
        }
    }

    private static String hex(byte[] bytes) {
        char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            chars[i * 2] = Character.forDigit((bytes[i] >> 4) & 15, 16);
            chars[i * 2 + 1] = Character.forDigit(bytes[i] & 15, 16);
        }
        return new String(chars);
    }

    @Override public void close() { database.close(); }
}
