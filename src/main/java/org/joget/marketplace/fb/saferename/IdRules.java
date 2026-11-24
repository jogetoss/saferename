package org.joget.marketplace.fb.saferename;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks a new field ID before anything is changed. A field ID is also the name of its column, "c_" + id, so the
 * length limit is the database's 64 characters less the prefix.
 */
public final class IdRules {

    /** The column prefix Joget gives a field's data. */
    public static final String COLUMN_PREFIX = "c_";

    /** The longest ID whose column ("c_" + id) fits MySQL's 64-character column name limit. */
    public static final int MAX_ID_LENGTH = 62;

    private static final Pattern ID = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    /** Names Joget uses for a form's own columns and fields. */
    static final Set<String> RESERVED = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "id", "dateCreated", "dateModified", "createdBy", "createdByName", "modifiedBy", "modifiedByName")));

    private IdRules() {
    }

    /** The column a field ID is stored in. */
    public static String columnOf(String id) {
        return COLUMN_PREFIX + id;
    }

    /**
     * The reason a new ID can't be used, or null when it can. Checks format, reserved names and length; clashes
     * with other fields are checked by the scanner, which knows the forms.
     */
    public static String problem(String oldId, String newId) {
        if (newId == null || newId.isEmpty()) {
            return "Type a new ID.";
        }
        if (!ID.matcher(newId).matches()) {
            return "Use letters, digits and underscores, starting with a letter.";
        }
        if (newId.length() > MAX_ID_LENGTH) {
            return "Use " + MAX_ID_LENGTH + " characters or fewer, so its column name fits the database.";
        }
        if (RESERVED.contains(newId)) {
            return "\"" + newId + "\" is a name Joget uses for every form. Choose another.";
        }
        if (newId.equals(oldId)) {
            return "The new ID is the same as the current one.";
        }
        return null;
    }

    /** True for a name safe to use in SQL unquoted. Table and column names are checked with this before SQL. */
    public static boolean isSqlIdentifier(String name) {
        return name != null && IDENTIFIER.matcher(name).matches();
    }

    /** True when the two IDs differ only in case, which MySQL treats as the same column name. */
    public static boolean caseOnlyChange(String oldId, String newId) {
        return oldId != null && newId != null && !oldId.equals(newId) && oldId.equalsIgnoreCase(newId);
    }
}
