package org.joget.marketplace.fb.saferename;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The rename history of an app version: one file per rename, holding the definitions as they were before, and as
 * the rename left them, so Undo can restore them and say what changed since. Kept in the server's wflow folder,
 * the last MAX_RENAMES per app version.
 */
public final class RenameStore {

    static final int MAX_RENAMES = 20;
    static final String SUFFIX = ".json";
    static final String APPLIED = "applied";
    static final String UNDONE = "undone";

    private RenameStore() {
    }

    /** The folder of an app version's history, under the server's base folder. */
    public static File folder(String baseDirectory, String appId, String appVersion) {
        String name = (appId + "_" + appVersion).replaceAll("[^A-Za-z0-9_.-]", "_");
        return new File(new File(baseDirectory, "app_saferename"), name);
    }

    /** The history files, newest first. Names are the time the rename was written, in milliseconds. */
    public static List<File> files(File folder) {
        File[] found = folder.listFiles((dir, name) -> name.matches("\\d+" + SUFFIX.replace(".", "\\.")));
        List<File> list = new ArrayList<>(found == null ? new ArrayList<>() : Arrays.asList(found));
        list.sort((a, b) -> Long.compare(stamp(b), stamp(a)));
        return list;
    }

    private static long stamp(File file) {
        return Long.parseLong(file.getName().substring(0, file.getName().length() - SUFFIX.length()));
    }

    /** Writes a rename's record, and removes the oldest beyond MAX_RENAMES. Returns the record's id. */
    public static String write(File folder, JSONObject record) throws IOException {
        if (!folder.isDirectory() && !folder.mkdirs()) {
            throw new IOException("Could not make " + folder);
        }
        long time = record.optLong("time", System.currentTimeMillis());
        File file = new File(folder, time + SUFFIX);
        while (file.exists()) {
            time++;
            file = new File(folder, time + SUFFIX);
        }
        record.put("id", Long.toString(time));
        record.put("time", time);
        Files.write(file.toPath(), record.toString().getBytes(StandardCharsets.UTF_8));
        List<File> all = files(folder);
        for (int i = MAX_RENAMES; i < all.size(); i++) {
            Files.deleteIfExists(all.get(i).toPath());
        }
        return record.getString("id");
    }

    /** A record by id, or null when there is none. */
    public static JSONObject read(File folder, String id) throws IOException {
        if (id == null || !id.matches("\\d+")) {
            return null;
        }
        File file = new File(folder, id + SUFFIX);
        return file.isFile() ? parse(file) : null;
    }

    /** Replaces a record's state, after an undo. */
    public static void setState(File folder, JSONObject record, String state) throws IOException {
        record.put("state", state);
        Files.write(new File(folder, record.getString("id") + SUFFIX).toPath(),
                record.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Short summaries for the history list. */
    public static JSONArray summaries(File folder) throws IOException {
        JSONArray list = new JSONArray();
        for (File file : files(folder)) {
            JSONObject record = parse(file);
            JSONObject item = new JSONObject();
            item.put("id", record.optString("id"));
            item.put("time", record.optLong("time"));
            item.put("user", record.optString("user"));
            item.put("formName", record.optString("formName"));
            item.put("oldId", record.optString("oldId"));
            item.put("newId", record.optString("newId"));
            item.put("state", record.optString("state", APPLIED));
            item.put("changes", record.optJSONArray("changes") == null ? 0 : record.getJSONArray("changes").length());
            item.put("rowsCopied", record.optLong("rowsCopied"));
            list.put(item);
        }
        return list;
    }

    /**
     * The changes whose definition no longer matches what the rename left: someone edited it since. Undo asks
     * before replacing these.
     */
    public static List<JSONObject> changedSince(JSONObject record, java.util.Map<String, JSONObject> current) {
        List<JSONObject> changed = new ArrayList<>();
        JSONArray changes = record.optJSONArray("changes");
        for (int i = 0; changes != null && i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            JSONObject now = current.get(change.optString("kind") + ":" + change.optString("id"));
            if (now == null) {
                changed.add(change);
            } else if (!new JSONObject(change.optString("after")).similar(now)) {
                changed.add(change);
            }
        }
        return changed;
    }

    /** The report of one rename, as plain text: what was asked, what changed, and what wasn't checked. */
    public static String report(JSONObject record) {
        StringBuilder text = new StringBuilder();
        text.append("Safe Rename report\n");
        text.append("Form: ").append(record.optString("formName")).append(" (").append(record.optString("formId")).append(")\n");
        text.append("Field: ").append(record.optString("oldId")).append(" -> ").append(record.optString("newId")).append('\n');
        text.append("When: ").append(new java.util.Date(record.optLong("time"))).append(" by ").append(record.optString("user")).append('\n');
        text.append("Data: ").append(record.optString("dataMode")).append(", ").append(record.optLong("rowsCopied"))
                .append(" values copied to ").append(record.optString("newColumn")).append(" (old column ")
                .append(record.optString("oldColumn")).append(" kept)\n");
        text.append("State: ").append(record.optString("state")).append("\n\nDefinitions changed:\n");
        JSONArray changes = record.optJSONArray("changes");
        for (int i = 0; changes != null && i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            text.append("  - ").append(change.optString("kind")).append(": ").append(change.optString("name"))
                    .append(" (").append(change.optString("id")).append(")\n");
        }
        text.append("\nNot scanned in this version: user views and menus, process tools, other apps, API Builder.\n");
        return text.toString();
    }

    private static JSONObject parse(File file) throws IOException {
        try {
            return new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException("The history file " + file.getName() + " can't be read.", e);
        }
    }
}
