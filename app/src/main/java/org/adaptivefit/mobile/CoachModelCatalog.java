package org.adaptivefit.mobile;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Last successful model lists, keyed by the stored seal rather than the active connection. */
final class CoachModelCatalog {
    private static final String FILE = "model-switch-models.json";
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9.-]*");
    private static final Pattern LEVEL = Pattern.compile("[a-z]{1,16}");
    private static final int KEY_FRAGMENT_LENGTH = 8;
    private static final Pattern SHORT_NUMERIC_TOKEN = Pattern.compile("(?<![0-9])[0-9]{5,7}(?![0-9])");
    private static final int DATE_DIGITS = 8;
    private static final Pattern CALENDAR_DATE = Pattern.compile(
            "(?<=-)(?:[0-9]{4}-[0-9]{2}-[0-9]{2}|[0-9]{8})(?=-|$)");
    static volatile Runnable beforeReplace;

    record Owner(CoachModels.Vendor vendor, int number, String seal) {
        @Override public String toString() { return vendor + " #" + number; }
    }
    record Models(String revision, List<CoachModels.Choice> choices) {}
    private record Snapshot(String revision, Map<Owner, Models> entries) {}

    private CoachModelCatalog() {}

    static Models read(Context context, Owner owner) {
        return owner == null ? null : read(context).entries.get(owner);
    }

    private static File file(Context context) {
        return new File(new File(context.getDataDir(), "files"), FILE);
    }

    private static Snapshot read(Context context) {
        try {
            File file = file(context);
            if (!file.isFile()) return empty();
            JSONObject json = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            if (!Integer.valueOf(1).equals(json.get("version"))) return empty();
            String revision = UUID.fromString(json.getString("revision")).toString();
            Map<Owner, Models> entries = new LinkedHashMap<>();
            JSONArray stored = json.getJSONArray("entries");
            for (int i = 0; i < stored.length(); i++) {
                JSONObject entry = stored.getJSONObject(i);
                CoachModels.Vendor vendor = CoachModels.Vendor.valueOf(entry.getString("vendor"));
                int number = entry.getInt("number");
                String seal = entry.getString("seal");
                if (number <= 0 || !seal.matches("[A-Za-z0-9+/]{43}=")) return empty();
                Owner owner = new Owner(vendor, number, seal);
                JSONArray choices = entry.getJSONArray("choices");
                List<CoachModels.Choice> models = new ArrayList<>();
                for (int c = 0; c < choices.length(); c++) {
                    JSONObject choice = choices.getJSONObject(c);
                    String id = choice.getString("id");
                    if (!validId(vendor, id)) return empty();
                    List<String> levels = new ArrayList<>();
                    JSONArray efforts = choice.getJSONArray("efforts");
                    for (int e = 0; e < efforts.length(); e++) {
                        String level = efforts.getString(e);
                        if (!LEVEL.matcher(level).matches()) return empty();
                        levels.add(level);
                    }
                    models.add(new CoachModels.Choice(id, id, levels, choice.getBoolean("adaptive")));
                }
                String entryRevision = UUID.fromString(entry.getString("revision")).toString();
                if (entries.put(owner, new Models(entryRevision, Collections.unmodifiableList(models))) != null) {
                    return empty();
                }
            }
            return new Snapshot(revision, entries);
        } catch (IOException | JSONException | IllegalArgumentException unreadable) {
            return empty();
        }
    }

    private static Snapshot empty() {
        return new Snapshot("", Collections.emptyMap());
    }

    static boolean replace(Context context, Owner owner, List<CoachModels.Choice> models,
                           BooleanSupplier authorized, Supplier<Set<Owner>> liveOwners)
            throws IOException, JSONException {
        String revision = UUID.randomUUID().toString();
        while (true) {
            Snapshot base;
            Set<Owner> live;
            synchronized (CoachSettings.LOCK) {
                if (!authorized.getAsBoolean()) return false;
                base = read(context);
                live = liveOwners.get();
            }
            Map<Owner, Models> entries = new LinkedHashMap<>(base.entries);
            entries.keySet().retainAll(live);
            entries.put(owner, new Models(revision, models));
            File target = file(context);
            File temp = File.createTempFile("model-switch-", ".tmp", context.getFilesDir());
            try {
                byte[] encoded = encode(revision, entries).toString().getBytes(StandardCharsets.UTF_8);
                try (FileOutputStream stream = new FileOutputStream(temp)) {
                    stream.write(encoded);
                    stream.getFD().sync();
                }
                Runnable observer = beforeReplace;
                if (observer != null) observer.run();
                synchronized (CoachSettings.LOCK) {
                    if (!authorized.getAsBoolean()) return false;
                    if (!base.revision.equals(read(context).revision) || !live.equals(liveOwners.get())) continue;
                    Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                    return true;
                }
            } finally {
                Files.deleteIfExists(temp.toPath());
            }
        }
    }

    private static JSONObject encode(String revision, Map<Owner, Models> entries) throws JSONException {
        JSONArray result = new JSONArray();
        for (Map.Entry<Owner, Models> entry : entries.entrySet()) {
            Owner owner = entry.getKey();
            JSONArray choices = new JSONArray();
            for (CoachModels.Choice choice : entry.getValue().choices) {
                choices.put(new JSONObject().put("id", choice.id()).put("efforts", new JSONArray(choice.efforts()))
                        .put("adaptive", choice.adaptive()));
            }
            result.put(new JSONObject().put("vendor", owner.vendor.name()).put("number", owner.number)
                    .put("seal", owner.seal).put("revision", entry.getValue().revision).put("choices", choices));
        }
        return new JSONObject().put("version", 1).put("revision", revision).put("entries", result);
    }

    static List<CoachModels.Choice> accept(CoachModels.Vendor vendor, List<CoachModels.Choice> received, String key) {
        Map<String, CoachModels.Choice> accepted = new LinkedHashMap<>();
        String normalizedKey = normalize(key);
        List<String> numericTokens = new ArrayList<>();
        Matcher digits = SHORT_NUMERIC_TOKEN.matcher(key);
        while (digits.find()) numericTokens.add(digits.group());
        for (CoachModels.Choice choice : received) {
            String id = choice.id();
            if (!validId(vendor, id)) continue;
            String normalizedId = normalize(id);
            if (containsKeyMaterial(normalizedId, normalizedKey)
                    || containsReflectedNumber(id, normalizedId, numericTokens)) continue;
            List<String> efforts = new ArrayList<>();
            for (String level : choice.efforts()) {
                if (LEVEL.matcher(level).matches() && !containsKeyMaterial(level, normalizedKey)
                        && !efforts.contains(level)) efforts.add(level);
            }
            accepted.putIfAbsent(id, new CoachModels.Choice(id, id, efforts, choice.adaptive()));
        }
        return new ArrayList<>(accepted.values());
    }

    private static boolean validId(CoachModels.Vendor vendor, String id) {
        return id != null && ID.matcher(id).matches() && !id.endsWith("-") && !id.endsWith(".")
                && !id.contains("--") && !id.contains("..") && !id.contains(".-") && !id.contains("-.") && (vendor == CoachModels.Vendor.OPENAI
                ? CoachModels.openAi(id) != null : id.startsWith("claude-"));
    }

    private static boolean containsReflectedNumber(String id, String normalizedId, List<String> numericTokens) {
        BitSet dates = null;
        for (String token : numericTokens) {
            for (int start = normalizedId.indexOf(token); start >= 0; start = normalizedId.indexOf(token, start + 1)) {
                if (dates == null) dates = normalizedDateStarts(id);
                int dateStart = dates.previousSetBit(start);
                // A short version has at most four digits. A longer match must fit inside one calendar date.
                if (dateStart < 0 || start + token.length() > dateStart + DATE_DIGITS) return true;
            }
        }
        return false;
    }

    private static BitSet normalizedDateStarts(String id) {
        BitSet starts = new BitSet();
        Matcher dates = CALENDAR_DATE.matcher(id);
        int cursor = 0;
        int offset = 0;
        while (dates.find()) {
            // The validated ID normalizes by removing only its dots and hyphens.
            while (cursor < dates.start()) {
                char character = id.charAt(cursor++);
                if (character != '-' && character != '.') offset++;
            }
            String date = dates.group();
            DateTimeFormatter format = date.length() == DATE_DIGITS
                    ? DateTimeFormatter.BASIC_ISO_DATE : DateTimeFormatter.ISO_LOCAL_DATE;
            if (CoachSettings.validDate(date, format)) starts.set(offset);
            cursor = dates.end();
            offset += DATE_DIGITS;
        }
        return starts;
    }

    private static boolean containsKeyMaterial(String text, String normalizedKey) {
        if (normalizedKey.isEmpty()) return false;
        if (text.contains(normalizedKey)) return true;
        for (int start = 0; start + KEY_FRAGMENT_LENGTH <= normalizedKey.length(); start++) {
            if (text.contains(normalizedKey.substring(start, start + KEY_FRAGMENT_LENGTH))) return true;
        }
        return false;
    }

    private static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}
