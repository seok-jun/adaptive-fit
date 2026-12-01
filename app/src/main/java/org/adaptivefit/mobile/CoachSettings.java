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
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.regex.Pattern;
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
            return new Connection(next, vendor, model, effort, efforts, adaptive, false, null);
        }

        @Override public String toString() {
            return vendor.name() + (consented ? "" : " revoked");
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
                cached = readActive(context, prefs(context).getString(ACTIVE, null));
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
            if (loaded && cached != null) return cachedCardConnection(context, cached);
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
                    return new CardConnection(CardStatus.REVOKED, vendor, displayModel(context, json, model), null, Collections.emptyList());
                }
                if (loaded) return cardConnection(CardStatus.KEY_UNREADABLE);

                List<String> efforts = readEfforts(json);
                String effort = json.isNull("effort") ? null : json.getString("effort");
                if (!CoachModels.selectable(efforts, effort)) return cardConnection(CardStatus.KEY_UNREADABLE);
                json.getBoolean("adaptive"); // Keep the same snapshot validation as the full connection read.
                if (onKeyCheck != null) onKeyCheck.run();
                if (cardKeyReadable(json, vendor)) {
                    return displayedCard(context, CardStatus.CONNECTED, vendor, json, model, effort, efforts);
                }
            } catch (IOException | XmlPullParserException | JSONException | IllegalArgumentException invalid) {
                // Invalid metadata is shown as a connection that needs attention.
            }
            return cardConnection(CardStatus.KEY_UNREADABLE);
        }
    }

    private static CardConnection cachedCardConnection(Context context, Connection connection) {
        JSONObject json = displaySlot(context, connection, true);
        return displayedCard(context, connection.consented ? CardStatus.CONNECTED : CardStatus.REVOKED,
                connection.vendor, json, json == null ? connection.model : json.optString("model", connection.model),
                connection.effort, connection.efforts);
    }

    private static CardConnection displayedCard(Context context, CardStatus status, CoachModels.Vendor vendor,
                                                JSONObject json, String model, String effort, List<String> efforts) {
        List<String> visible = effort != null && !CoachModels.LEVELS.contains(effort)
                ? Collections.emptyList() : displayEfforts(efforts);
        return new CardConnection(status, vendor, displayModel(context, json, model), displayEffort(effort), visible);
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

    static final Set<String> KNOWN_MODEL_WORDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "gpt", "claude", "opus", "sonnet", "haiku", "mini", "nano", "turbo", "preview",
            "latest", "instruct", "astra", "sol", "terra", "luna")));
    private static final Pattern VERSION_WORD = Pattern.compile("v?[0-9](?:\\.?[0-9]){0,3}|o[0-9]{1,4}|4o");
    private static final Pattern COMPACT_DATE = Pattern.compile("[0-9]{8}");
    private static final Pattern YEAR = Pattern.compile("[0-9]{4}");
    private static final Pattern DATE_PART = Pattern.compile("[0-9]{2}");

    static String displayModel(String model, Set<String> catalog, Set<String> words) {
        if (model == null) return null;
        if (catalog.contains(model)) return model;
        String[] parts = model.split("-", -1);
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (i + 2 < parts.length && YEAR.matcher(part).matches()
                    && DATE_PART.matcher(parts[i + 1]).matches() && DATE_PART.matcher(parts[i + 2]).matches()) {
                if (!validDate(part + "-" + parts[i + 1] + "-" + parts[i + 2], DateTimeFormatter.ISO_LOCAL_DATE)) {
                    return "저장된 모델";
                }
                i += 2;
            } else if (COMPACT_DATE.matcher(part).matches()) {
                if (!validDate(part, DateTimeFormatter.BASIC_ISO_DATE)) return "저장된 모델";
            } else if (!words.contains(part) && !VERSION_WORD.matcher(part).matches()) {
                return "저장된 모델";
            }
        }
        return model;
    }

    private static boolean validDate(String value, DateTimeFormatter format) {
        try {
            return LocalDate.parse(value, format).getYear() > 0;
        } catch (DateTimeException invalid) {
            return false;
        }
    }

    static String displayEffort(String effort) {
        if (effort == null || CoachModels.LEVELS.contains(effort)) return effort;
        return "저장된 추론 수준";
    }

    static List<String> displayEfforts(List<String> efforts) {
        return CoachModels.LEVELS.stream().filter(efforts::contains).collect(java.util.stream.Collectors.toList());
    }

    static String displayModel(Context context, JSONObject slot, String model) {
        List<CoachModels.Choice> choices = context == null || slot == null ? null : modelCatalog(context, slot);
        Set<String> ids = new HashSet<>();
        if (choices != null) for (CoachModels.Choice choice : choices) ids.add(choice.id());
        return displayModel(model, ids, KNOWN_MODEL_WORDS);
    }

    static String displayModel(Context context, Connection connection) {
        synchronized (LOCK) {
            return displayModel(context, context == null ? null : displaySlot(context, connection, false), connection.model);
        }
    }

    private static JSONObject displaySlot(Context context, Connection connection, boolean card) {
        try {
            String stored = cardPreference(preferencesDirectory(context), PREFS, ACTIVE, true);
            if (stored == null) return null;
            JSONObject json = new JSONObject(stored);
            if (!connection.vendor.name().equals(json.getString("vendor"))) return null;
            if (!connection.generation.equals(json.getString("generation"))
                    && !(card && !connection.consented && connection == cached)) return null;
            return json;
        } catch (IOException | XmlPullParserException | JSONException invalid) {
            return null;
        }
    }

    private static File preferencesDirectory(Context context) {
        return new File(context.getApplicationContext().getDataDir(), "shared_prefs");
    }

    private static CoachModelCatalog.Owner catalogOwner(JSONObject json) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String field : Arrays.asList("key", "iv")) {
                byte[] value = Base64.decode(json.getString(field), Base64.NO_WRAP);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value.length).array());
                digest.update(value);
            }
            return new CoachModelCatalog.Owner(CoachModels.Vendor.valueOf(json.getString("vendor")),
                    json.has("number") ? json.getInt("number") : 1,
                    Base64.encodeToString(digest.digest(), Base64.NO_WRAP));
        } catch (NoSuchAlgorithmException | JSONException | IllegalArgumentException invalid) {
            return null;
        }
    }

    private static List<CoachModels.Choice> modelCatalog(Context context, JSONObject slot) {
        CoachModelCatalog.Models models = CoachModelCatalog.read(context, catalogOwner(slot));
        return models == null ? null : models.choices();
    }

    private static Set<CoachModelCatalog.Owner> catalogOwners(Context context) {
        Set<CoachModelCatalog.Owner> owners = new HashSet<>();
        try {
            for (Map.Entry<String, String> entry : modelPreferences(preferencesDirectory(context)).entrySet()) {
                ModelSlot slot = modelSlot(entry.getKey(), entry.getValue());
                if (slot != null) {
                    CoachModelCatalog.Owner owner = catalogOwner(new JSONObject(slot.raw));
                    if (owner != null) owners.add(owner);
                }
            }
        } catch (IOException | XmlPullParserException | JSONException unreadable) {
            // Final authorization separately fails closed if the selected slot cannot be read.
        }
        return owners;
    }

    enum ModelStatus { READY, DISCONNECTED, REVOKED, UNREADABLE }
    enum ModelSave { SAVED, CHANGED, INVALID, KEY_UNREADABLE, FAILED }

    /** The UI can retain and compare a choice without accessing the stored record. */
    static final class ModelSelection {
        private final ModelSlot parent;
        private final ModelSlot target;

        private ModelSelection(ModelSlot parent, ModelSlot target) {
            this.parent = parent;
            this.target = target;
        }

        String activeGeneration() { return parent == null ? null : restoreGeneration(parent.generation); }
        String generation() { return restoreGeneration(target.generation); }

        boolean same(ModelSelection other) {
            return other != null && Objects.equals(parent, other.parent) && target.equals(other.target);
        }
    }

    private static String restoreGeneration(String generation) {
        try {
            String canonical = UUID.fromString(generation).toString();
            return canonical.equals(generation) ? canonical : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static final class ModelSession {
        private ModelSelection selected;
        private ModelSelection confirmed;
        private ModelRefresh refresh;

        void select(ModelSelection selection) {
            ModelRefresh cancelled = null;
            synchronized (LOCK) {
                if (selected == null || !selected.same(selection)) {
                    confirmed = null;
                    cancelled = detachRefresh();
                }
                selected = selection;
            }
            if (cancelled != null) cancelled.abort();
        }

        void cancelRefresh() {
            ModelRefresh cancelled;
            synchronized (LOCK) { cancelled = detachRefresh(); }
            if (cancelled != null) cancelled.abort();
        }

        private ModelRefresh detachRefresh() {
            ModelRefresh cancelled = refresh;
            refresh = null;
            if (cancelled != null) refreshes.remove(lineage(cancelled.selection.target), cancelled);
            return cancelled;
        }
    }

    record ModelChoice(String title, List<String> efforts) {}
    record ModelOption(ModelSelection selection, CoachModels.Vendor vendor, int number, boolean active,
                       String model, String effort, List<String> efforts, String catalogRevision,
                       List<ModelChoice> choices, int savedIndex, boolean savedEffortValid) {}

    record ModelSettings(ModelStatus status, List<ModelOption> options) {}

    private record ModelSlot(String name, int number, CoachModels.Vendor vendor, String generation,
                             boolean consented, String raw) {
        @Override public String toString() { return vendor + " #" + number; }
    }

    private record ModelSlots(ModelStatus status, ModelSlot active, List<ModelSlot> eligible) {
        ModelSlot target(ModelSelection selection) {
            if (selection == null || !Objects.equals(active, selection.parent)
                    || (status != ModelStatus.READY && status != ModelStatus.DISCONNECTED)) return null;
            for (ModelSlot slot : eligible) if (slot.equals(selection.target)) return slot;
            return null;
        }
    }

    private static Map<String, String> modelPreferences(File directory)
            throws IOException, XmlPullParserException {
        File file = new File(directory, PREFS + ".xml.bak");
        if (!file.isFile()) file = new File(directory, PREFS + ".xml");
        Map<String, String> result = new HashMap<>();
        if (!file.isFile()) return result;
        try (FileInputStream stream = new FileInputStream(file)) {
            XmlPullParser xml = Xml.newPullParser();
            xml.setInput(stream, null);
            xml.nextTag();
            xml.require(XmlPullParser.START_TAG, null, "map");
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.getEventType() != XmlPullParser.START_TAG || xml.getDepth() != 2) continue;
                String name = xml.getAttributeValue(null, "name");
                if (name != null && (name.equals(ACTIVE) || name.startsWith(SAVED))) {
                    String value = "string".equals(xml.getName()) ? xml.nextText() : null;
                    if (result.containsKey(name)) value = null;
                    result.put(name, value);
                }
            }
        }
        return result;
    }

    private static ModelSlot modelSlot(String name, String raw) {
        if (raw == null) return null;
        try {
            JSONObject json = new JSONObject(raw);
            Object number = json.has("number") ? json.get("number") : 1;
            if (!Integer.valueOf(1).equals(json.get("version")) || !(number instanceof Integer n)
                    || n <= 0 || (!name.equals(ACTIVE) && !name.equals(SAVED + n))
                    || !(json.get("generation") instanceof String generation) || generation.isEmpty()
                    || !(json.get("model") instanceof String model) || model.isEmpty()
                    || !(json.get("vendor") instanceof String owner)
                    || !(json.get("consented") instanceof Boolean consented)
                    || !(json.get("adaptive") instanceof Boolean)
                    || !json.has("effort") || (!json.isNull("effort") && !(json.get("effort") instanceof String))
                    || !(json.get("key") instanceof String key) || !(json.get("iv") instanceof String iv)
                    || !sealedFormat(key, iv)) return null;
            JSONArray efforts = json.getJSONArray("efforts");
            for (int i = 0; i < efforts.length(); i++) if (!(efforts.get(i) instanceof String)) return null;
            return new ModelSlot(name, n, CoachModels.Vendor.valueOf(owner), generation, consented, raw);
        } catch (JSONException | IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean sealedFormat(String key, String iv) {
        return key.matches("[A-Za-z0-9+/]+={0,2}") && iv.matches("[A-Za-z0-9+/]+={0,2}")
                && Base64.decode(key, Base64.NO_WRAP).length > 16 && Base64.decode(iv, Base64.NO_WRAP).length == 12;
    }

    private static boolean activeBlocked(ModelSlot slot) {
        RequestPermit permit = requestPermits.get(lineage(slot));
        return blocked.contains(slot.generation)
                && (permit == null || !permit.previouslyBlocked || !ACTIVE.equals(permit.role)
                    || cached != requestAnchor || !slot.raw.equals(requestActive));
    }

    private static ModelSlots modelSlots(Context context) {
        try {
            File directory = preferencesDirectory(context);
            Map<String, String> stored = modelPreferences(directory);
            ModelSlot current = modelSlot(ACTIVE, stored.get(ACTIVE));
            if (current == null && stored.containsKey(ACTIVE)) {
                return new ModelSlots(ModelStatus.UNREADABLE, null, Collections.emptyList());
            }
            if (current != null && (!current.consented || activeBlocked(current)
                    || (loaded && cached != null && !cached.consented)
                    || cardPreference(directory, TOMBSTONES, current.generation, false) != null)) {
                return new ModelSlots(ModelStatus.REVOKED, current, Collections.emptyList());
            }
            if (current != null && (stored.containsKey(SAVED + current.number)
                    || (loaded && (cached == null || !current.generation.equals(cached.generation))))) {
                return new ModelSlots(ModelStatus.UNREADABLE, current, Collections.emptyList());
            }
            if (current == null && loaded && cached != null) {
                return new ModelSlots(ModelStatus.UNREADABLE, null, Collections.emptyList());
            }
            List<ModelSlot> eligible = new ArrayList<>();
            if (current != null) eligible.add(current);
            for (Map.Entry<String, String> entry : stored.entrySet()) {
                if (!entry.getKey().startsWith(SAVED)) continue;
                ModelSlot slot = modelSlot(entry.getKey(), entry.getValue());
                if (slot != null && slot.consented && (current == null || current.vendor != slot.vendor)
                        && cardPreference(directory, TOMBSTONES, slot.generation, false) == null) {
                    eligible.add(slot);
                }
            }
            eligible.sort((a, b) -> Integer.compare(a.number, b.number));
            return new ModelSlots(current == null ? ModelStatus.DISCONNECTED : ModelStatus.READY, current, eligible);
        } catch (IOException | XmlPullParserException | RuntimeException invalid) {
            return new ModelSlots(ModelStatus.UNREADABLE, null, Collections.emptyList());
        }
    }

    static ModelSettings readModelSettings(Context context) {
        synchronized (LOCK) {
            ModelSlots slots = modelSlots(context);
            List<ModelOption> options = new ArrayList<>();
            for (ModelSlot slot : slots.eligible) {
                try {
                    JSONObject json = new JSONObject(slot.raw);
                    String effort = json.isNull("effort") ? null : json.getString("effort");
                    String model = json.getString("model");
                    CoachModelCatalog.Models catalog = CoachModelCatalog.read(context, catalogOwner(json));
                    List<ModelChoice> choices = new ArrayList<>();
                    Set<String> ids = new HashSet<>();
                    int savedIndex = -1;
                    if (catalog != null) {
                        for (CoachModels.Choice choice : catalog.choices()) {
                            if (model.equals(choice.id())) savedIndex = choices.size();
                            ids.add(choice.id());
                            choices.add(new ModelChoice(choice.id(), displayEfforts(choice.efforts())));
                        }
                    }
                    List<String> supported = displayEfforts(readEfforts(json));
                    List<String> selectedLevels = savedIndex == -1 ? supported : choices.get(savedIndex).efforts();
                    options.add(new ModelOption(new ModelSelection(slots.active, slot), slot.vendor, slot.number,
                            slot.name.equals(ACTIVE), displayModel(model, ids, KNOWN_MODEL_WORDS),
                            displayEffort(effort), supported, catalog == null ? null : catalog.revision(),
                            Collections.unmodifiableList(choices), savedIndex,
                            effort == null || selectedLevels.contains(effort)));
                } catch (JSONException invalid) {
                    return new ModelSettings(ModelStatus.UNREADABLE, Collections.emptyList());
                }
            }
            return new ModelSettings(slots.status, Collections.unmodifiableList(options));
        }
    }

    static boolean confirmModelSelection(Context context, ModelSession session, ModelSelection selection) {
        synchronized (LOCK) {
            if (selection == null || !selection.same(session.selected)) return false;
            ModelSlot target = modelSlots(context).target(selection);
            if (target == null || target.name.equals(ACTIVE)) return false;
            session.confirmed = selection;
            return true;
        }
    }

    private static boolean authorized(ModelSlot slot, ModelSession session, ModelSelection selection) {
        return slot != null && selection.same(session.selected)
                && (slot.name.equals(ACTIVE) || selection.same(session.confirmed));
    }

    static ModelSave saveModelSettings(Context context, ModelSession session, ModelSelection selection,
                                       String catalogRevision, int modelIndex, String effort) {
        ModelSave result = commitModelSettings(context, session, selection, catalogRevision, modelIndex, effort);
        if (result == ModelSave.SAVED) CoachLink.cancelStale(context);
        return result;
    }

    private static ModelSave commitModelSettings(Context context, ModelSession session, ModelSelection selection,
                                                String catalogRevision, int modelIndex, String effort) {
        synchronized (LOCK) {
            try {
                if (loaded) syncRequestWindow(prefs(context));
                ModelSlots slots = modelSlots(context);
                ModelSlot slot = slots.target(selection);
                if (!authorized(slot, session, selection)) return ModelSave.CHANGED;
                SharedPreferences preferences = prefs(context);
                syncRequestWindow(preferences);
                if (!Objects.equals(selection.parent == null ? null : selection.parent.raw,
                        preferences.getString(ACTIVE, null))
                        || !slot.raw.equals(preferences.getString(slot.name, null))
                        || tombstones(context).contains(slot.generation)) return ModelSave.CHANGED;
                JSONObject edited = new JSONObject(slot.raw);
                CoachModelCatalog.Models catalog = CoachModelCatalog.read(context, catalogOwner(edited));
                if (!Objects.equals(catalogRevision, catalog == null ? null : catalog.revision())) {
                    return ModelSave.CHANGED;
                }
                List<String> supported = readEfforts(edited);
                if (catalog != null) {
                    if (modelIndex < 0 || modelIndex >= catalog.choices().size()) return ModelSave.INVALID;
                    CoachModels.Choice choice = catalog.choices().get(modelIndex);
                    supported = choice.efforts();
                    edited.put("model", choice.id()).put("efforts", new JSONArray(supported))
                            .put("adaptive", choice.adaptive());
                } else if (modelIndex != -1) {
                    return ModelSave.INVALID;
                }
                if (effort != null && (!CoachModels.LEVELS.contains(effort) || !supported.contains(effort))) {
                    return ModelSave.INVALID;
                }
                String key = modelKey(slot, edited);
                if (key == null) return ModelSave.KEY_UNREADABLE;
                edited.put("effort", effort == null ? JSONObject.NULL : effort);
                Connection next = new Connection(slot.generation, slot.vendor, edited.getString("model"), effort,
                        supported, edited.getBoolean("adaptive"), true, key);
                Map<String, String> edits = new HashMap<>();
                if (!slot.name.equals(ACTIVE)) {
                    edits.put(slot.name, null);
                    ModelSlot old = slots.active;
                    if (old != null) {
                        String archive = SAVED + old.number;
                        if (preferences.contains(archive)) return ModelSave.CHANGED;
                        edits.put(archive, old.raw);
                    }
                }
                String raw = edited.toString();
                edits.put(ACTIVE, raw);
                if (!commitSlots(preferences, edits, modelCommit)) return ModelSave.FAILED;
                publishModelChange(preferences, slots.active, slot, next, raw);
                session.confirmed = null;
                return ModelSave.SAVED;
            } catch (RuntimeException | JSONException invalid) {
                return ModelSave.FAILED;
            }
        }
    }

    private static final Map<KeyLineage, ModelRefresh> refreshes = new HashMap<>();

    static final class ModelRefresh {
        private final ModelSession session;
        private final ModelSelection selection;
        private Thread worker;

        private ModelRefresh(ModelSession session, ModelSelection selection) {
            this.session = session;
            this.selection = selection;
        }

        boolean current() {
            synchronized (LOCK) {
                return session.refresh == this && refreshes.get(lineage(selection.target)) == this;
            }
        }

        private void abort() {
            Thread running;
            synchronized (LOCK) { running = worker; }
            if (running != null) {
                running.interrupt();
                CoachHttp.abort(running);
            }
        }

        private ModelSlot authorizedSlot(Context context) {
            if (!current()) return null;
            ModelSlot slot = modelSlots(context).target(selection);
            return authorized(slot, session, selection) ? slot : null;
        }
    }

    static ModelRefresh beginModelRefresh(ModelSession session, ModelSelection selection) {
        ModelRefresh previous;
        ModelRefresh next;
        synchronized (LOCK) {
            if (session.refresh != null || !selection.same(session.selected)) return null;
            next = new ModelRefresh(session, selection);
            session.refresh = next;
            previous = refreshes.put(lineage(selection.target), next);
        }
        if (previous != null) previous.abort();
        return next;
    }

    static void endModelRefresh(ModelRefresh refresh) {
        synchronized (LOCK) {
            if (refresh.session.refresh == refresh) refresh.session.detachRefresh();
        }
    }

    static void refreshModels(Context context, ModelRefresh refresh) throws DailyCoach.Failure {
        Context app = context.getApplicationContext();
        CoachModelCatalog.Owner owner;
        String key;
        KeyLineage target;
        try {
            synchronized (LOCK) {
                ModelSlot slot = refresh.authorizedSlot(app);
                if (slot == null) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
                JSONObject json = new JSONObject(slot.raw);
                owner = catalogOwner(json);
                if (owner == null) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
                target = lineage(slot);
                key = modelKey(slot, json);
                if (key == null) throw new DailyCoach.Failure(DailyCoach.Failure.Kind.AUTH);
                refresh.worker = Thread.currentThread();
            }
            java.util.function.BooleanSupplier allowed = () -> {
                synchronized (LOCK) {
                    ModelSlot slot = refresh.authorizedSlot(app);
                    if (slot == null) return false;
                    try {
                        return owner.equals(catalogOwner(new JSONObject(slot.raw)));
                    } catch (JSONException invalid) {
                        return false;
                    }
                }
            };
            List<CoachModels.Choice> choices = CoachModelCatalog.accept(owner.vendor(),
                    CoachLink.refreshModels(owner.vendor(), key, target, allowed), key);
            if (!CoachModelCatalog.replace(app, owner, choices, allowed, () -> catalogOwners(app))) {
                throw new DailyCoach.Failure(DailyCoach.Failure.Kind.CHANGED);
            }
        } catch (IOException | JSONException | RuntimeException invalid) {
            throw new DailyCoach.Failure(DailyCoach.Failure.Kind.INVALID);
        } finally {
            synchronized (LOCK) { refresh.worker = null; }
        }
    }

    private static String modelKey(ModelSlot slot, JSONObject metadata) {
        if (slot.name.equals(ACTIVE) && loaded && cached != null && cached.consented
                && slot.generation.equals(cached.generation) && slot.vendor == cached.vendor) return cached.key();
        try {
            byte[] clear = decryptKey(metadata, slot.vendor);
            if (clear == null) return null;
            try {
                return new String(clear, StandardCharsets.UTF_8);
            } finally {
                Arrays.fill(clear, (byte) 0);
            }
        } catch (GeneralSecurityException | IOException | JSONException | IllegalArgumentException invalid) {
            return null;
        }
    }

    record KeyLineage(CoachModels.Vendor vendor, int number, String generation) {}

    static final class RequestPermit {
        private final KeyLineage lineage;
        private final boolean previouslyBlocked;
        private String role;

        private RequestPermit(KeyLineage lineage, String role, boolean previouslyBlocked) {
            this.lineage = lineage;
            this.role = role;
            this.previouslyBlocked = previouslyBlocked;
        }

        boolean belongsTo(KeyLineage key) { return lineage.equals(key); }
    }

    private static final Map<KeyLineage, RequestPermit> requestPermits = new HashMap<>();
    private static Connection requestAnchor;
    private static String requestActive;
    private static String requestCleared;

    private static KeyLineage lineage(ModelSlot slot) {
        return new KeyLineage(slot.vendor, slot.number, slot.generation);
    }

    private static void syncRequestWindow(SharedPreferences preferences) {
        String active = preferences.getString(ACTIVE, null);
        String cleared = preferences.getString(CLEARED, null);
        if (requestAnchor != cached || !Objects.equals(requestActive, active)
                || !Objects.equals(requestCleared, cleared)) requestPermits.clear();
        requestAnchor = cached;
        requestActive = active;
        requestCleared = cleared;
    }

    static RequestPermit captureRequest(Context context, Connection connection) {
        synchronized (LOCK) {
            SharedPreferences preferences = prefs(context);
            syncRequestWindow(preferences);
            ModelSlot slot = modelSlot(ACTIVE, requestActive);
            if (connection == null || !connection.consented || connection != requestAnchor
                    || slot == null || connection.vendor != slot.vendor
                    || !connection.generation.equals(slot.generation) || !slot.consented
                    || activeBlocked(slot) || tombstones(context).contains(slot.generation)) return null;
            return requestPermits.computeIfAbsent(lineage(slot),
                    key -> new RequestPermit(key, ACTIVE, false));
        }
    }

    static boolean canUseRequest(Context context, RequestPermit permit) {
        if (permit == null) return false;
        synchronized (LOCK) {
            try {
                SharedPreferences preferences = prefs(context);
                syncRequestWindow(preferences);
                if (requestPermits.get(permit.lineage) != permit) return false;
                ModelSlot slot = modelSlot(permit.role, preferences.getString(permit.role, null));
                if (slot != null && slot.consented && permit.lineage.equals(lineage(slot))
                        && (!blocked.contains(slot.generation) || permit.previouslyBlocked)
                        && !tombstones(context).contains(slot.generation)) return true;
                requestPermits.remove(permit.lineage);
                return false;
            } catch (RuntimeException unreadable) {
                requestPermits.clear();
                return false;
            }
        }
    }

    static void retireDeletedKey(KeyLineage deleted) {
        synchronized (LOCK) { requestPermits.remove(deleted); }
    }

    private static void publishModelChange(SharedPreferences preferences, ModelSlot previous, ModelSlot target,
                                           Connection next, String raw) {
        if (!ACTIVE.equals(target.name)) {
            if (previous != null) {
                RequestPermit outgoing = requestPermits.get(lineage(previous));
                if (outgoing != null) outgoing.role = SAVED + previous.number;
            }
            RequestPermit incoming = requestPermits.computeIfAbsent(lineage(target),
                    key -> new RequestPermit(key, ACTIVE, blocked.contains(target.generation)));
            incoming.role = ACTIVE;
        }
        cached = next;
        loaded = true;
        requestAnchor = next;
        requestActive = raw;
        requestCleared = preferences.getString(CLEARED, null);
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
        KeyLineage deleted = null;
        synchronized (LOCK) {
            String slot = selected.active ? ACTIVE : SAVED + selected.number;
            String current = prefs(context).getString(slot, null);
            if (!selected.snapshot.equals(current)) return false;
            if (!selected.active) {
                ModelSlot target = modelSlot(slot, current);
                if (target != null) deleted = lineage(target);
            }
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
        if (removed && deleted != null) CoachLink.cancelDeletedKey(deleted);
        return removed;
    }

    /** Models a cold start for tests: forgets everything that is not on disk. */
    static void reload() {
        synchronized (LOCK) {
            loaded = false;
            cached = null;
            blocked.clear();
            requestPermits.clear();
            requestAnchor = null;
            requestActive = null;
            requestCleared = null;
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
    static volatile Predicate<SharedPreferences.Editor> modelCommit;

    private static boolean commitSlots(SharedPreferences prefs, Map<String, String> edits) {
        return commitSlots(prefs, edits, null);
    }

    private static boolean commitSlots(SharedPreferences prefs, Map<String, String> edits,
                                       Predicate<SharedPreferences.Editor> commit) {
        SharedPreferences.Editor forward = prefs.edit();
        SharedPreferences.Editor rollback = prefs.edit();
        for (Map.Entry<String, String> entry : edits.entrySet()) {
            String slot = entry.getKey();
            // SharedPreferences treats a null string as removal.
            rollback.putString(slot, prefs.getString(slot, null));
            forward.putString(slot, entry.getValue());
        }
        if (commit == null ? forward.commit() : commit.test(forward)) return true;
        rollback.commit();
        return false;
    }

    private static Connection read(Context context, String stored) {
        return read(stored, generation -> revokedOnDisk(context, generation), false);
    }

    private static Connection readActive(Context context, String stored) {
        return read(stored, generation -> revokedOnDisk(context, generation), true);
    }

    private static Connection read(String stored, Predicate<String> revoked, boolean activeOnly) {
        if (stored == null) return null;
        try {
            JSONObject json = new JSONObject(stored);
            if (json.getInt("version") != 1) return null;
            CoachModels.Vendor vendor = CoachModels.Vendor.valueOf(json.getString("vendor"));
            List<String> efforts = readEfforts(json);
            String effort = json.isNull("effort") ? null : json.getString("effort");
            String generation = json.getString("generation");
            // A revoked generation stays revoked even if its consented snapshot is what the disk kept.
            boolean consented = json.getBoolean("consented") && !revoked.test(generation);
            String model = json.getString("model");
            boolean adaptive = json.getBoolean("adaptive");
            if (activeOnly && !consented) {
                return new Connection(generation, vendor, model, effort, efforts, adaptive, false, null);
            }
            if (!CoachModels.selectable(efforts, effort)) return null;
            byte[] clear = decryptKey(json, vendor);
            if (clear == null) return null;
            try {
                return new Connection(generation, vendor, model, effort, efforts, adaptive, consented,
                        new String(clear, StandardCharsets.UTF_8));
            } finally {
                Arrays.fill(clear, (byte) 0);
            }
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

    static volatile Runnable onModelKeyCheck;

    private static byte[] decryptKey(JSONObject json, CoachModels.Vendor vendor)
            throws GeneralSecurityException, IOException, JSONException {
        Runnable observer = onModelKeyCheck;
        if (observer != null) observer.run();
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
