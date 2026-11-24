package org.joget.marketplace.fb.saferename;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds references to a field ID in a process definition's XPDL text: hash variables, SQL column names and quoted
 * IDs (XML-escaped quotes included). Each line with a match becomes a report-only edit. The XPDL's tool settings are
 * not verified in DX 9.1.1, so these are never applied: the plan tells the user to change them in the process designer.
 */
public final class ProcessScanner {

    private static final int SNIPPET_LENGTH = 160;

    private ProcessScanner() {
    }

    /**
     * The matching lines of one process package. sameTableForms are the forms whose hash variables count.
     */
    public static List<Edit> scan(String processKey, String processName, String xpdl, String oldId, String table, Set<String> sameTableForms) {
        List<Edit> edits = new ArrayList<>();
        if (xpdl == null || xpdl.isEmpty()) {
            return edits;
        }
        Pattern hash = Pattern.compile("#form\\.([A-Za-z0-9_\\-]+)\\." + Pattern.quote(oldId) + "#");
        Pattern sql = Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(IdRules.columnOf(oldId)) + "(?![A-Za-z0-9_])");
        Pattern quoted = Pattern.compile("(?:&quot;|\"|')" + Pattern.quote(oldId) + "(?:&quot;|\"|')");
        // Column names and quoted IDs count only when the process names the renamed table. Hash variables always count,
        // as they name a form, and only the forms on the table are checked.
        boolean related = Pattern.compile("(?<![A-Za-z0-9_])app_fd_" + Pattern.quote(table) + "(?![A-Za-z0-9_])").matcher(xpdl).find();
        String[] lines = xpdl.split("\\r?\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String kind = null;
            Matcher hm = hash.matcher(line);
            while (hm.find() && kind == null) {
                if (sameTableForms.contains(hm.group(1))) {
                    kind = "hash variable";
                }
            }
            if (kind == null && related && sql.matcher(line).find()) {
                kind = "SQL column";
            }
            if (kind == null && related && quoted.matcher(line).find()) {
                kind = "quoted ID";
            }
            if (kind != null) {
                edits.add(new Edit("process", processKey, processName, "/xpdl/" + (i + 1),
                        "Process " + processName + ", line " + (i + 1) + " · " + kind, Edit.MANUAL,
                        line, line, snippet(line), false));
            }
        }
        return edits;
    }

    /** The line, decoded from XML and cut to a readable length. */
    static String snippet(String line) {
        String text = line.trim().replace("&quot;", "\"").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">");
        return text.length() > SNIPPET_LENGTH ? text.substring(0, SNIPPET_LENGTH) + "…" : text;
    }
}
