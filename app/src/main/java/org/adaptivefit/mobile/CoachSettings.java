package org.adaptivefit.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Xml;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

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
    private static final String SAVED = "saved.";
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
                cached = read(context, prefs(context).getString(ACTIVE, null));
                loaded = true;
            }
            return cached;
        }
    }

    enum CardStatus { DISCONNECTED, REVOKED, KEY_UNREADABLE, CONNECTED }

    record CardConnection(CardStatus status, CoachModels.Vendor vendor, String model, String effort,
                          List<String> efforts) {}

    /** Local connection metadata for the dashboard. The key never leaves this class through this path. */
    static CardConnection cardConnection(Context context) {
        return cardConnection(context, null);
    }

    /** The optional test observer runs just before a cold key check. */
    static CardConnection cardConnection(Context context, Runnable onKeyCheck) {
        synchronized (LOCK) {
            if (loaded && cached != null) return cardConnection(cached);
            File directory = new File(context.getApplicationContext().getDataDir(), "shared_prefs");
            try {
                String stored = cardPreference(directory, PREFS, ACTIVE, true);
                if (stored == null) return cardConnection(CardStatus.DISCONNECTED);

                JSONObject json = new JSONObject(stored);
                if (json.getInt("version") != 1) return cardConnection(CardStatus.KEY_UNREADABLE);
                String generation = json.getString("generation");
                boolean revoked = !json.getBoolean("consented") || blocked.contains(generation)
                        || cardPreference(directory, TOMBSTONES, generation, false) != null;
                CoachModels.Vendor vendor = CoachModels.Vendor.valueOf(json.getString("vendor"));
                String model = json.getString("model");
                if (revoked) {
                    return new CardConnection(CardStatus.REVOKED, vendor, model, null, Collections.emptyList());
                }
                if (loaded) return cardConnection(CardStatus.KEY_UNREADABLE);

                List<String> efforts = readEfforts(json);
                String effort = json.isNull("effort") ? null : json.getString("effort");
                if (!CoachModels.selectable(efforts, effort)) return cardConnection(CardStatus.KEY_UNREADABLE);
                json.getBoolean("adaptive"); // Keep the same snapshot validation as the full connection read.
                if (onKeyCheck != null) onKeyCheck.run();
                if (cardKeyReadable(json, vendor)) {
                    return new CardConnection(CardStatus.CONNECTED, vendor, model, effort, List.copyOf(efforts));
                }
            } catch (IOException | XmlPullParserException | JSONException | IllegalArgumentException invalid) {
                // Invalid metadata is shown as a connection that needs attention.
            }
            return cardConnection(CardStatus.KEY_UNREADABLE);
        }
    }

    private static CardConnection cardConnection(Connection connection) {
        return new CardConnection(connection.consented ? CardStatus.CONNECTED : CardStatus.REVOKED,
                connection.vendor, connection.model, connection.effort, connection.efforts);
    }

    private static boolean cardKeyReadable(JSONObject json, CoachModels.Vendor vendor) {
        try {
            byte[] clear = decryptKey(json, vendor);
            if (clear == null) return false;
            Arrays.fill(clear, (byte) 0);
            return true;
        } catch (Exception unreadable) {
            return false;
        }
    }

    // SharedPreferences can create its directory or restore a .bak file on an initial read.
    private static String cardPreference(File directory, String store, String name, boolean valueNeeded)
            throws IOException, XmlPullParserException {
        File file = new File(directory, store + ".xml.bak");
        if (!file.isFile()) file = new File(directory, store + ".xml");
        if (!file.isFile()) return null;
        try (FileInputStream stream = new FileInputStream(file)) {
            XmlPullParser xml = Xml.newPullParser();
            xml.setInput(stream, null);
            xml.nextTag();
            xml.require(XmlPullParser.START_TAG, null, "map");
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.getEventType() == XmlPullParser.START_TAG && xml.getDepth() == 2
                        && name.equals(xml.getAttributeValue(null, "name"))) {
                    if (!valueNeeded) return name;
                    xml.require(XmlPullParser.START_TAG, null, "string");
                    return xml.nextText();
                }
            }
        }
        return null;
    }

    private static CardConnection cardConnection(CardStatus status) {
        return new CardConnection(status, null, null, null, Collections.emptyList());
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
        save(context, vendor, model, effort, efforts, adaptive, key, null);
    }

    static void save(Context context, CoachModels.Vendor vendor, String model, String effort,
                     List<String> efforts, boolean adaptive, String key, SavedKey replace) throws GeneralSecurityException {
        if (vendor == null || model == null || model.isEmpty() || key == null || key.isEmpty()
                || !CoachModels.selectable(efforts, effort)) {
            throw new IllegalArgumentException("Incomplete connection");
        }
        try {
            synchronized (LOCK) {
                List<SavedKey> saved = savedKeys(context, null);
                if (replace != null && (replace.vendor != vendor || !saved.contains(replace))) {
                    throw new IllegalStateException("Selection changed");
                }
                SavedKey match = replace;
                for (SavedKey other : saved) {
                    if (other.vendor != vendor || other.equals(replace)) continue;
                    Connection existing = read(context, other.snapshot);
                    if (existing != null && existing.key.equals(key)) {
                        if (replace != null) throw new IllegalArgumentException("Key already saved");
                        match = other;
                        break;
                    }
                }
                String old = storedGeneration(context);
                cached = null;
                loaded = true;
                if (old != null) blocked.add(old);
                try {
                    write(context, new Connection(UUID.randomUUID().toString(), vendor, model, effort, efforts,
                            adaptive, true, key), saved, match);
                } catch (GeneralSecurityException failed) {
                    if (old != null && !tombstone(context, old)) {
                        // If only the independent opt-out failed, try the original sealed snapshot too.
                        SharedPreferences prefs = prefs(context);
                        try {
                            JSONObject prior = new JSONObject(prefs.getString(ACTIVE, null));
                            prefs.edit().putString(ACTIVE, prior.put("consented", false).toString()).commit();
                        } catch (JSONException unreadable) {
                            // The generation check above already excludes an unreadable snapshot.
                        }
                    }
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
            removed = prefs(context).edit().clear().putString(CLEARED, UUID.randomUUID().toString()).commit();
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

    static boolean deleteSelected(Context context, SavedKey selected) {
        boolean removed;
        synchronized (LOCK) {
            String slot = selected.active ? ACTIVE : SAVED + selected.number;
            String current = prefs(context).getString(slot, null);
            if (!selected.snapshot.equals(current)) return false;
            if (selected.active) {
                String generation = generationOf(current);
                if (cached != null) blocked.add(cached.generation);
                if (generation != null) {
                    blocked.add(generation);
                    tombstone(context, generation);
                }
                cached = null;
                loaded = true;
            }
            Map<String, String> edits = new HashMap<>();
            edits.put(slot, null);
            removed = commitSlots(prefs(context), edits);
        }
        if (selected.active) CoachLink.cancelStale(context);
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

    record SavedKey(int number, CoachModels.Vendor vendor, String model, String snapshot, boolean active) {
        Connection unlock(Context context) {
            synchronized (LOCK) {
                String current = prefs(context).getString(active ? ACTIVE : SAVED + number, null);
                return snapshot.equals(current) ? read(context, snapshot) : null;
            }
        }

        @Override public String toString() {
            return vendor + " #" + number;
        }
    }

    static List<SavedKey> savedKeys(Context context, CoachModels.Vendor vendor) {
        synchronized (LOCK) {
            List<SavedKey> keys = new ArrayList<>();
            for (Map.Entry<String, ?> entry : prefs(context).getAll().entrySet()) {
                boolean active = ACTIVE.equals(entry.getKey());
                if (!active && !entry.getKey().startsWith(SAVED)) continue;
                if (!(entry.getValue() instanceof String snapshot)) continue;
                try {
                    JSONObject json = new JSONObject(snapshot);
                    CoachModels.Vendor owner = CoachModels.Vendor.valueOf(json.getString("vendor"));
                    int number = json.has("number") ? json.getInt("number") : 1;
                    if (number <= 0 || (!active && !entry.getKey().equals(SAVED + number))) continue;
                    if (vendor == null || vendor == owner) {
                        keys.add(new SavedKey(number, owner, json.getString("model"), snapshot, active));
                    }
                } catch (JSONException | IllegalArgumentException ignored) {
                    // An unreadable entry cannot be selected.
                }
            }
            keys.sort((a, b) -> Integer.compare(a.number, b.number));
            return keys;
        }
    }

    private static void write(Context context, Connection connection, List<SavedKey> saved, SavedKey match)
            throws GeneralSecurityException {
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
            SharedPreferences prefs = prefs(context);
            Map<String, String> edits = new HashMap<>();
            int highest = 0;
            for (SavedKey item : saved) {
                highest = Math.max(highest, item.number);
                if (item.active && !item.equals(match)) {
                    if (prefs.contains(SAVED + item.number)) {
                        throw new GeneralSecurityException("Conflicting key number");
                    }
                    edits.put(SAVED + item.number, item.snapshot);
                }
            }
            int number;
            if (match != null) {
                number = match.number;
                if (!match.active) edits.put(SAVED + number, null);
            } else {
                do {
                    if (highest == Integer.MAX_VALUE) throw new GeneralSecurityException("No key number available");
                    number = ++highest;
                } while (prefs.contains(SAVED + number));
            }
            edits.put(ACTIVE, json.put("number", number).toString());
            if (!commitSlots(prefs, edits)) {
                throw new GeneralSecurityException("Settings were not stored");
            }
            cached = connection;
        } catch (JSONException unexpected) {
            throw new GeneralSecurityException("Settings were not stored");
        }
    }

    /** A failed SharedPreferences commit still mutates the live map. Undo only the slots we edited
     * under LOCK, so a later successful edit cannot flush a failed save or deletion to disk. */
    private static boolean commitSlots(SharedPreferences prefs, Map<String, String> edits) {
        SharedPreferences.Editor forward = prefs.edit();
        SharedPreferences.Editor rollback = prefs.edit();
        for (Map.Entry<String, String> entry : edits.entrySet()) {
            String slot = entry.getKey();
            // SharedPreferences treats a null string as removal.
            rollback.putString(slot, prefs.getString(slot, null));
            forward.putString(slot, entry.getValue());
        }
        if (forward.commit()) return true;
        rollback.commit();
        return false;
    }

    private static Connection read(Context context, String stored) {
        return read(stored, generation -> revokedOnDisk(context, generation));
    }

    private static Connection read(String stored, Predicate<String> revoked) {
        if (stored == null) return null;
        try {
            JSONObject json = new JSONObject(stored);
            if (json.getInt("version") != 1) return null;
            CoachModels.Vendor vendor = CoachModels.Vendor.valueOf(json.getString("vendor"));
            List<String> efforts = readEfforts(json);
            String effort = json.isNull("effort") ? null : json.getString("effort");
            if (!CoachModels.selectable(efforts, effort)) return null;
            String generation = json.getString("generation");
            // A revoked generation stays revoked even if its consented snapshot is what the disk kept.
            boolean consented = json.getBoolean("consented") && !revoked.test(generation);
            byte[] clear = decryptKey(json, vendor);
            if (clear == null) return null;
            String key = new String(clear, StandardCharsets.UTF_8);
            return new Connection(generation, vendor, json.getString("model"), effort, efforts,
                    json.getBoolean("adaptive"), consented, key);
        } catch (Exception unreadable) {
            // Damaged settings or a lost Keystore key read as "not connected". Nothing is sent.
            return null;
        }
    }

    private static List<String> readEfforts(JSONObject json) throws JSONException {
        List<String> efforts = new ArrayList<>();
        JSONArray levels = json.getJSONArray("efforts");
        for (int i = 0; i < levels.length(); i++) efforts.add(levels.getString(i));
        return efforts;
    }

    private static byte[] decryptKey(JSONObject json, CoachModels.Vendor vendor)
            throws GeneralSecurityException, IOException, JSONException {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        store.load(null);
        if (!store.containsAlias(ALIAS)) return null;
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, (SecretKey) store.getKey(ALIAS, null),
                new GCMParameterSpec(128, Base64.decode(json.getString("iv"), Base64.NO_WRAP)));
        cipher.updateAAD(vendor.name().getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(Base64.decode(json.getString("key"), Base64.NO_WRAP));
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
