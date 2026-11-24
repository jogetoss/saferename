package org.joget.marketplace.fb.saferename;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Writes the chosen edits into a copy of a stored definition. Each edit names its value by JSON pointer and
 * states the value it expects; if the value differs, the definition changed after the scan and nothing is written.
 */
public final class Renamer {

    private Renamer() {
    }

    /** A copy of the definition with every selected edit applied. */
    public static JSONObject apply(JSONObject definition, List<Edit> selected) {
        JSONObject copy = new JSONObject(definition.toString());
        for (Edit edit : selected) {
            if (Edit.ALREADY_SAFE.equals(edit.tier)) {
                continue;
            }
            set(copy, edit.pointer, edit.before, edit.after);
        }
        return copy;
    }

    static void set(JSONObject root, String pointer, String before, String after) {
        String[] tokens = tokens(pointer);
        Object parent = root;
        for (int i = 0; i < tokens.length - 1; i++) {
            parent = child(parent, tokens[i], pointer);
        }
        String last = tokens[tokens.length - 1];
        Object current = child(parent, last, pointer);
        if (!(current instanceof String) || !current.equals(before)) {
            throw new IllegalStateException("The value at " + pointer + " changed since the scan. Scan again before applying.");
        }
        if (parent instanceof JSONObject) {
            ((JSONObject) parent).put(last, after);
        } else {
            ((JSONArray) parent).put(Integer.parseInt(last), after);
        }
    }

    static String[] tokens(String pointer) {
        if (pointer == null || !pointer.startsWith("/")) {
            throw new IllegalArgumentException("Bad pointer: " + pointer);
        }
        String[] parts = pointer.substring(1).split("/", -1);
        for (int i = 0; i < parts.length; i++) {
            parts[i] = parts[i].replace("~1", "/").replace("~0", "~");
        }
        return parts;
    }

    private static Object child(Object parent, String token, String pointer) {
        Object value;
        if (parent instanceof JSONObject) {
            value = ((JSONObject) parent).opt(token);
        } else if (parent instanceof JSONArray) {
            int index;
            try {
                index = Integer.parseInt(token);
            } catch (NumberFormatException e) {
                throw new IllegalStateException("No such item at " + pointer);
            }
            value = index >= 0 && index < ((JSONArray) parent).length() ? ((JSONArray) parent).opt(index) : null;
        } else {
            value = null;
        }
        if (value == null) {
            throw new IllegalStateException("No such value at " + pointer + ". Scan again before applying.");
        }
        return value;
    }
}
