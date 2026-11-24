package org.joget.marketplace.fb.saferename;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * A safety net for what the scanner doesn't change. It looks at every stored string (and every process line) for the
 * old field ID or its column, as a whole word, and reports each place it finds. Some of these are fine (a label that
 * happens to read the same, or a place the scanner already changes), so a hit is a question for the user, not a verdict.
 *
 * Before a rename it shows what is outside the plan. After the rename it should show nothing that matters.
 */
public final class Residue {

    private static final int SNIPPET_LENGTH = 160;

    /** One place the old ID or its column still appears. */
    public static final class Hit {
        public final String ownerKind;
        public final String ownerId;
        public final String ownerName;
        public final String pointer;
        public final String location;
        public final String snippet;

        Hit(String ownerKind, String ownerId, String ownerName, String pointer, String location, String snippet) {
            this.ownerKind = ownerKind;
            this.ownerId = ownerId;
            this.ownerName = ownerName;
            this.pointer = pointer;
            this.location = location;
            this.snippet = snippet;
        }

        /** The same key the plan uses for an edit, so hits the plan already covers can be left out. */
        public String key() {
            return ownerKind + ":" + ownerId + ":" + pointer;
        }

        public JSONObject toJson() {
            return new JSONObject().put("key", key()).put("ownerKind", ownerKind).put("ownerName", ownerName)
                    .put("location", location).put("snippet", snippet);
        }
    }

    private Residue() {
    }

    /** Whole-word matches of the old ID or its column in the stored definitions. The field's own ID value is skipped. */
    public static List<Hit> inDefinitions(List<RenameScanner.Owner> owners, String oldId) {
        Pattern pattern = wordPattern(oldId);
        List<Hit> hits = new ArrayList<>();
        for (RenameScanner.Owner owner : owners) {
            walk(owner.json, "", owner, pattern, hits);
        }
        return hits;
    }

    /** Whole-word matches in process package text, one hit per line. */
    public static List<Hit> inProcesses(String processKey, String processName, String xpdl, String oldId) {
        Pattern pattern = wordPattern(oldId);
        List<Hit> hits = new ArrayList<>();
        if (xpdl == null || xpdl.isEmpty()) {
            return hits;
        }
        String[] lines = xpdl.split("\\r?\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (pattern.matcher(lines[i]).find()) {
                hits.add(new Hit("process", processKey, processName, "/xpdl/" + (i + 1),
                        "Process " + processName + ", line " + (i + 1), snippet(lines[i], pattern)));
            }
        }
        return hits;
    }

    /**
     * Whether a stored definition relates to the renamed table: it is a form on the table, or it names the table, or it
     * reads a form on the table through formDefId or a #form. hash. Definitions on other tables are not this rename's.
     */
    public static boolean relatedOwner(RenameScanner.Owner owner, String table, java.util.Set<String> sameTableIds) {
        if (RenameScanner.KIND_FORM.equals(owner.kind) && table.equals(owner.tableName)) {
            return true;
        }
        return relatedText(owner.json.toString(), table, sameTableIds);
    }

    /** Whether a text (a definition's JSON, or process text) names the table, or a same-table form. */
    public static boolean relatedText(String text, String table, java.util.Set<String> sameTableIds) {
        if (Pattern.compile("(?<![A-Za-z0-9_])app_fd_" + Pattern.quote(table) + "(?![A-Za-z0-9_])").matcher(text).find()) {
            return true;
        }
        for (String id : sameTableIds) {
            if (text.contains("\"" + RenameScanner.FORM_REF + "\":\"" + id + "\"") || text.contains("#form." + id + ".")) {
                return true;
            }
        }
        return false;
    }

    /** The old ID as a whole word, or its column (c_ and the ID) as a whole word. */
    static Pattern wordPattern(String oldId) {
        return Pattern.compile("(?<![A-Za-z0-9_])(c_)?" + Pattern.quote(oldId) + "(?![A-Za-z0-9_])");
    }

    private static void walk(Object node, String pointer, RenameScanner.Owner owner, Pattern pattern, List<Hit> hits) {
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                walk(array.opt(i), pointer + "/" + i, owner, pattern, hits);
            }
        } else if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            for (String key : obj.keySet()) {
                walk(obj.opt(key), pointer + "/" + RenameScanner.escape(key), owner, pattern, hits);
            }
        } else if (node instanceof String) {
            String text = (String) node;
            // The field's own ID value is the rename's own job, not residue
            if (pointer.endsWith("/properties/id")) {
                return;
            }
            if (pattern.matcher(text).find()) {
                hits.add(new Hit(owner.kind, owner.id, owner.name, pointer,
                        owner.kind + " " + owner.name + " · " + lastKey(pointer), snippet(text, pattern)));
            }
        }
    }

    private static String lastKey(String pointer) {
        int slash = pointer.lastIndexOf('/');
        return slash < 0 ? pointer : pointer.substring(slash + 1);
    }

    /** The text around the first match, cut to a readable length. */
    static String snippet(String text, Pattern pattern) {
        Matcher m = pattern.matcher(text);
        int at = m.find() ? m.start() : 0;
        int from = Math.max(0, text.lastIndexOf('\n', at) + 1);
        int to = text.indexOf('\n', at);
        String line = text.substring(from, to < 0 ? text.length() : to).trim();
        return line.length() > SNIPPET_LENGTH ? line.substring(0, SNIPPET_LENGTH) + "…" : line;
    }
}
