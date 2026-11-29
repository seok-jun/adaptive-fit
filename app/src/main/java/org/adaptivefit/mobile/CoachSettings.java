package org.adaptivefit.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The single active AI connection, stored as one atomic snapshot in app-private, non-backed-up
 * preferences. The API key is encrypted with an Android Keystore AES-GCM key and is never shown again.
 */
final class CoachSettings {
    /** Settings replacement, send permission and saving answers are ordered through this lock. */
    static final Object LOCK = new Object();
    private static final String PREFS = "coach_connection", ACTIVE = "active", ALIAS = "adaptivefit_coach_key";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static Connection cached;
    private static boolean loaded;

    /** Immutable. Requests capture one of these; a new save produces a new generation. */
    static final class Connection {
        final String generation;
        final CoachModels.Vendor vendor;
        final String model, effort;
        final List<String> efforts;
        final boolean adaptive, consented;
        private final String key;

        Connection(String generation, CoachModels.Vendor vendor, String model, String effort, List<String> efforts,
                   boolean adaptive, boolean consented, String key) {
            this.generation = generation;
            this.vendor = vendor;
            this.model = model;
            this.effort = effort;
            this.efforts = Collections.unmodifiableList(new ArrayList<>(efforts));
            this.adaptive = adaptive;
            this.consented = consented;
            this.key = key;
        }

        String key() {
            return key;
        }

        @Override public String toString() {
            return vendor + " " + model + " " + (effort == null ? "default" : effort) + (consented ? "" : " revoked");
        }
    }

    private CoachSettings() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static Connection active(Context context) {
        synchronized (LOCK) {
            if (!loaded) {
                cached = read(context);
                loaded = true;
            }
            return cached;
        }
    }

    /** The generation of a consented connection, or null when nothing may be sent. */
    static String generation(Context context) {
        Connection connection = active(context);
        return connection != null && connection.consented ? connection.generation : null;
    }

    static boolean isCurrent(Context context, String generation) {
        return generation != null && generation.equals(generation(context));
    }

    static void save(Context context, CoachModels.Vendor vendor, String model, String effort,
                     List<String> efforts, boolean adaptive, String key) throws GeneralSecurityException {
        if (vendor == null || model == null || model.isEmpty() || key == null || key.isEmpty()
                || !CoachModels.selectable(efforts, effort)) {
            throw new IllegalArgumentException("Incomplete connection");
        }
        try {
            synchronized (LOCK) {
                write(context, new Connection(UUID.randomUUID().toString(), vendor, model, effort, efforts, adaptive,
                        true, key));
            }
        } finally {
            // Even a failed write already invalidated the old generation.
            CoachLink.cancelStale(context);
        }
    }

    static void revoke(Context context) throws GeneralSecurityException {
        try {
            synchronized (LOCK) {
                Connection current = active(context);
                if (current == null) return;
                write(context, new Connection(UUID.randomUUID().toString(), current.vendor, current.model,
                        current.effort, current.efforts, current.adaptive, false, current.key));
            }
        } finally {
            CoachLink.cancelStale(context);
        }
    }

    static void delete(Context context) {
        synchronized (LOCK) {
            cached = null;
            loaded = true;
            prefs(context).edit().remove(ACTIVE).commit();
            try {
                KeyStore store = KeyStore.getInstance(KEYSTORE);
                store.load(null);
                if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS);
            } catch (Exception ignored) {
                // The snapshot is gone; an orphaned key cannot decrypt anything that is still stored.
            }
        }
        CoachLink.cancelStale(context);
    }

    /** For tests and the in-memory view after another component replaced the stored snapshot. */
    static void reload() {
        synchronized (LOCK) {
            loaded = false;
            cached = null;
        }
    }

    private static void write(Context context, Connection connection) throws GeneralSecurityException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secret());
            cipher.updateAAD(connection.vendor.name().getBytes(StandardCharsets.UTF_8));
            byte[] sealed = cipher.doFinal(connection.key.getBytes(StandardCharsets.UTF_8));
            JSONObject json = new JSONObject()
                    .put("version", 1)
                    .put("generation", connection.generation)
                    .put("vendor", connection.vendor.name())
                    .put("model", connection.model)
                    .put("effort", connection.effort == null ? JSONObject.NULL : connection.effort)
                    .put("efforts", new JSONArray(connection.efforts))
                    .put("adaptive", connection.adaptive)
                    .put("consented", connection.consented)
                    .put("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                    .put("key", Base64.encodeToString(sealed, Base64.NO_WRAP));
            // Make the old generation invalid before the write can fail half-way.
            cached = null;
            loaded = true;
            if (!prefs(context).edit().putString(ACTIVE, json.toString()).commit()) {
                throw new GeneralSecurityException("Settings were not stored");
            }
            cached = connection;
        } catch (JSONException unexpected) {
            throw new GeneralSecurityException("Settings were not stored");
        }
    }

    private static Connection read(Context context) {
        String stored = prefs(context).getString(ACTIVE, null);
        if (stored == null) return null;
        try {
            JSONObject json = new JSONObject(stored);
            if (json.getInt("version") != 1) return null;
            CoachModels.Vendor vendor = CoachModels.Vendor.valueOf(json.getString("vendor"));
            List<String> efforts = new ArrayList<>();
            JSONArray levels = json.getJSONArray("efforts");
            for (int i = 0; i < levels.length(); i++) efforts.add(levels.getString(i));
            String effort = json.isNull("effort") ? null : json.getString("effort");
            if (!CoachModels.selectable(efforts, effort)) return null;
            KeyStore store = KeyStore.getInstance(KEYSTORE);
            store.load(null);
            if (!store.containsAlias(ALIAS)) return null;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, (SecretKey) store.getKey(ALIAS, null),
                    new GCMParameterSpec(128, Base64.decode(json.getString("iv"), Base64.NO_WRAP)));
            cipher.updateAAD(vendor.name().getBytes(StandardCharsets.UTF_8));
            String key = new String(cipher.doFinal(Base64.decode(json.getString("key"), Base64.NO_WRAP)),
                    StandardCharsets.UTF_8);
            return new Connection(json.getString("generation"), vendor, json.getString("model"), effort, efforts,
                    json.getBoolean("adaptive"), json.getBoolean("consented"), key);
        } catch (Exception unreadable) {
            // Damaged settings or a lost Keystore key read as "not connected". Nothing is sent.
            return null;
        }
    }

    private static SecretKey secret() throws GeneralSecurityException {
        try {
            KeyStore store = KeyStore.getInstance(KEYSTORE);
            store.load(null);
            if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .setKeySize(256)
                    .build());
            return generator.generateKey();
        } catch (java.io.IOException unavailable) {
            throw new GeneralSecurityException("Keystore unavailable");
        }
    }
}
