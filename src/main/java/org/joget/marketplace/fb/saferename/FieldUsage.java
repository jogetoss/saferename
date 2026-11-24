package org.joget.marketplace.fb.saferename;

import java.util.List;

/**
 * Counts how many places use a field, for the badge in the field picker and for the safe delete warning. The field's
 * own ID edits and workflow variable mappings (already safe) are not uses.
 */
public final class FieldUsage {

    private FieldUsage() {
    }

    /** True when an edit is a use of the field, rather than the field's own ID or a workflow mapping. */
    static boolean isUse(Edit edit) {
        return !Edit.ALREADY_SAFE.equals(edit.tier) && !edit.pointer.endsWith("/properties/id");
    }

    /** The number of uses among the edits. */
    public static int uses(List<Edit> edits) {
        int count = 0;
        for (Edit edit : edits) {
            if (isUse(edit)) {
                count++;
            }
        }
        return count;
    }
}
