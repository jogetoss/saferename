package org.joget.marketplace.fb.saferename;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * References to a field in other apps that store to the same table. Other apps can't be changed from this app, so
 * these are reported only (tier outside): a form on the same table, and any text that names the column or the table.
 * Scanning every app costs time on a server with many apps, so the caller decides whether to run this.
 */
public final class OtherApps {

    private static final int SNIPPET_LENGTH = 160;

    private OtherApps() {
    }

    /**
     * The report-only edits for one other app's definitions. Pointers are prefixed with the app id so keys stay unique.
     */
    public static List<Edit> scan(String appId, String appName, List<RenameScanner.Owner> owners, String table, String oldId) {
        List<Edit> edits = new ArrayList<>();
        String column = IdRules.columnOf(oldId);
        Pattern columnPattern = Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(column) + "(?![A-Za-z0-9_])");
        Pattern tablePattern = Pattern.compile("(?<![A-Za-z0-9_])app_fd_" + Pattern.quote(table) + "(?![A-Za-z0-9_])");
        for (RenameScanner.Owner owner : owners) {
            if (RenameScanner.KIND_FORM.equals(owner.kind) && table.equals(owner.tableName)) {
                edits.add(new Edit("app", appId, appName, "/" + owner.kind + "/" + owner.id,
                        "App " + appName + " · form " + owner.name, Edit.OUTSIDE, table, table,
                        "Stores to the same table. Its field will not follow the rename.", false));
            }
            // Column names count in a form on the table, or in any owner whose text names the table
            boolean inScope = (RenameScanner.KIND_FORM.equals(owner.kind) && table.equals(owner.tableName))
                    || tablePattern.matcher(owner.json.toString()).find();
            collect(owner.json, "", owner, appId, appName, inScope ? null : tablePattern, columnPattern, edits);
        }
        return edits;
    }

    /**
     * Collects the strings that name the column (or the table). When table is null, the owner is on the table, so the
     * column alone is enough; otherwise the text must also name the table.
     */
    private static void collect(Object node, String pointer, RenameScanner.Owner owner, String appId, String appName,
            Pattern table, Pattern column, List<Edit> edits) {
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                collect(array.opt(i), pointer + "/" + i, owner, appId, appName, table, column, edits);
            }
        } else if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            for (String key : obj.keySet()) {
                collect(obj.opt(key), pointer + "/" + RenameScanner.escape(key), owner, appId, appName, table, column, edits);
            }
        } else if (node instanceof String) {
            String text = (String) node;
            boolean namesColumn = column.matcher(text).find();
            boolean namesTable = table != null && table.matcher(text).find();
            // On the table: the column is enough. Elsewhere: the text must name the table.
            boolean names = table == null ? namesColumn : namesTable;
            if (names) {
                String what = namesColumn ? "names the column" : "reads the table";
                edits.add(new Edit("app", appId, appName, "/" + owner.kind + "/" + owner.id + pointer,
                        "App " + appName + " · " + owner.kind + " " + owner.name + " " + what, Edit.OUTSIDE,
                        text, text, snippet(text, column, table == null ? column : table), false));
            }
        }
    }

    static String snippet(String text, Pattern column, Pattern table) {
        int at = 0;
        var m = column.matcher(text);
        var t = table.matcher(text);
        if (m.find()) {
            at = m.start();
        } else if (t.find()) {
            at = t.start();
        }
        int from = Math.max(0, text.lastIndexOf('\n', at) + 1);
        int to = text.indexOf('\n', at);
        String line = text.substring(from, to < 0 ? text.length() : to).trim();
        return line.length() > SNIPPET_LENGTH ? line.substring(0, SNIPPET_LENGTH) + "…" : line;
    }
}
