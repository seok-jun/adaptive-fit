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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * Revoking or deleting stops sending in this process first; on disk the opt-out is kept twice, in the
 * snapshot and in an independent tombstone of the revoked generation, and neither needs the Keystore.
 */
final class CoachSettings {
    /** Settings replacement, send permission and saving answers are ordered through this lock. */
    static final Object LOCK = new Object();
    private static final String PREFS = "coach_connection", ACTIVE = "active", CLEARED = "cleared";
    private static final String TOMBSTONES = "coach_revoked", ALIAS = "adaptivefit_coach_key";
    private static final String KEYSTORE = "AndroidKeyStore";
    // Only the generation on disk can come back, so a few recent tombstones are enough.
    private static final int MAX_TOMBSTONES = 16;
    private static Connection cached;
    private static boolean loaded;
    // Generations revoked in this process, even if neither durable write landed.
    private static final Set<String> blocked = new HashSet<>();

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

        Connection revoked(String next) {
            return new Connection(next, vendor, model, effort, efforts, adaptive, false, key);
        }

        @Override public String toString() {
            return vendor + " " + model + " " + (effort == null ? "default" : effort) + (consented ? "" : " revoked");
        }
    }

    private CoachSettings() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static SharedPreferences tombstones(Context context) {
        return context.getApplicationContext().getSharedPreferences(TOMBSTONES, Context.MODE_PRIVATE);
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
                String old = storedGeneration(context);
                // The old generation stops here, before the Keystore or the disk can fail.
                cached = null;
                loaded = true;
                if (old != null) blocked.add(old);
                try {
                    write(context, new Connection(UUID.randomUUID().toString(), vendor, model, effort, efforts,
                            adaptive, true, key));
                } catch (GeneralSecurityException failed) {
                    // The screen reports "not connected"; keep that true after a restart as well.
                    if (old != null) tombstone(context, old);
                    throw failed;
                }
            }
        } finally {
            CoachLink.cancelStale(context);
        }
    }

    /**
     * Withdraws consent without touching the Keystore: the stored snapshot keeps its sealed key and only
     * its generation and consent change. Throws when neither the snapshot nor the tombstone could be stored;
     * this process sends nothing either way.
     */
    static void revoke(Context context) throws GeneralSecurityException {
        try {
            synchronized (LOCK) {
                String stored = prefs(context).getString(ACTIVE, null);
                Connection current = active(context);
                String old = generationOf(stored), next = UUID.randomUUID().toString();
                cached = current == null ? null : current.revoked(next);
                loaded = true;
                if (current != null) blocked.add(current.generation);
                if (old == null) return; // Nothing on disk could read as consented.
                blocked.add(old);
                boolean tombstoned = tombstone(context, old), rewritten;
                try {
                    JSONObject json = new JSONObject(stored).put("generation", next).put("consented", false);
                    rewritten = prefs(context).edit().putString(ACTIVE, json.toString()).commit();
                } catch (JSONException unreadable) {
                    rewritten = false;
                }
                if (!tombstoned && !rewritten) throw new GeneralSecurityException("Revocation was not stored");
            }
        } finally {
            CoachLink.cancelStale(context);
        }
    }

    /**
     * Removes the sealed key and its Keystore key. True only when the stored key is gone from disk;
     * on false nothing is sent in this process and a cold start cannot decrypt or use what is left.
     */
    static boolean delete(Context context) {
        boolean removed;
        synchronized (LOCK) {
            String old = storedGeneration(context);
            if (cached != null) blocked.add(cached.generation);
            cached = null;
            loaded = true;
            if (old != null) {
                blocked.add(old);
                tombstone(context, old);
            }
            // A fresh marker forces a disk write even if an earlier failed commit already dropped the
            // snapshot from the in-memory copy of these preferences.
            removed = prefs(context).edit().remove(ACTIVE).putString(CLEARED, UUID.randomUUID().toString()).commit();
            try {
                KeyStore store = KeyStore.getInstance(KEYSTORE);
                store.load(null);
                if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS);
            } catch (Exception ignored) {
                // Without the snapshot an orphaned Keystore key decrypts nothing; with it, the tombstone holds.
            }
        }
        CoachLink.cancelStale(context);
        return removed;
    }

    /** Models a cold start for tests: forgets everything that is not on disk. */
    static void reload() {
        synchronized (LOCK) {
            loaded = false;
            cached = null;
            blocked.clear();
        }
    }

    private static String storedGeneration(Context context) {
        return generationOf(prefs(context).getString(ACTIVE, null));
    }

    private static String generationOf(String stored) {
        if (stored == null) return null;
        try {
            Object generation = new JSONObject(stored).opt("generation");
            return generation instanceof String value ? value : null;
        } catch (JSONException unreadable) {
            return null;
        }
    }

    private static boolean tombstone(Context context, String generation) {
        SharedPreferences prefs = tombstones(context);
        SharedPreferences.Editor edit = prefs.edit().putLong(generation, System.currentTimeMillis());
        List<Map.Entry<String, ?>> entries = new ArrayList<>(prefs.getAll().entrySet());
        entries.removeIf(entry -> entry.getKey().equals(generation) || !(entry.getValue() instanceof Long));
        entries.sort((a, b) -> Long.compare((Long) b.getValue(), (Long) a.getValue()));
        for (int i = MAX_TOMBSTONES - 1; i < entries.size(); i++) edit.remove(entries.get(i).getKey());
        return edit.commit();
    }

    private static boolean revokedOnDisk(Context context, String generation) {
        return blocked.contains(generation) || tombstones(context).contains(generation);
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
            String generation = json.getString("generation");
            // A revoked generation stays revoked even if its consented snapshot is what the disk kept.
            boolean consented = json.getBoolean("consented") && !revokedOnDisk(context, generation);
            KeyStore store = KeyStore.getInstance(KEYSTORE);
            store.load(null);
            if (!store.containsAlias(ALIAS)) return null;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, (SecretKey) store.getKey(ALIAS, null),
                    new GCMParameterSpec(128, Base64.decode(json.getString("iv"), Base64.NO_WRAP)));
            cipher.updateAAD(vendor.name().getBytes(StandardCharsets.UTF_8));
            String key = new String(cipher.doFinal(Base64.decode(json.getString("key"), Base64.NO_WRAP)),
                    StandardCharsets.UTF_8);
            return new Connection(generation, vendor, json.getString("model"), effort, efforts,
                    json.getBoolean("adaptive"), consented, key);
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
