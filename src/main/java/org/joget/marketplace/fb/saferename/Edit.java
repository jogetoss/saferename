package org.joget.marketplace.fb.saferename;

import org.json.JSONObject;

/**
 * One change to one value in one stored definition (a form or a list). The pointer is a JSON pointer into that
 * definition, so the applier can find the value again after a fresh scan.
 */
public final class Edit {

    /** A property that holds a field ID, changed for certain. Ticked by default. */
    public static final String EXACT = "exact";
    /** An ID inside text (hash variable, SQL, BeanShell). Shown for review, not ticked. */
    public static final String REVIEW = "review";
    /** A place that follows the field without its ID. Listed, nothing to change. */
    public static final String ALREADY_SAFE = "already-safe";
    /** A reference in a process definition. Listed for changing by hand in the process designer; never applied. */
    public static final String MANUAL = "manual";
    /** A reference in another app that shares the table. Reported only; never applied. */
    public static final String OUTSIDE = "outside";

    public final String ownerKind;
    public final String ownerId;
    public final String ownerName;
    public final String pointer;
    public final String location;
    public final String tier;
    public final String before;
    public final String after;
    public final String snippet;
    public final boolean sameTable;

    public Edit(String ownerKind, String ownerId, String ownerName, String pointer, String location, String tier,
            String before, String after, String snippet, boolean sameTable) {
        this.ownerKind = ownerKind;
        this.ownerId = ownerId;
        this.ownerName = ownerName;
        this.pointer = pointer;
        this.location = location;
        this.tier = tier;
        this.before = before;
        this.after = after;
        this.snippet = snippet;
        this.sameTable = sameTable;
    }

    /** Identifies this edit across a scan and its apply. */
    public String key() {
        return ownerKind + ":" + ownerId + ":" + pointer;
    }

    /** True for the edits Safe Rename changes: exact references, and text matches the user ticks. */
    public boolean isApplied() {
        return EXACT.equals(tier) || REVIEW.equals(tier);
    }

    /** Ticked when the edit is certain. */
    public boolean selectedByDefault() {
        return EXACT.equals(tier);
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        json.put("key", key());
        json.put("ownerKind", ownerKind);
        json.put("ownerId", ownerId);
        json.put("ownerName", ownerName);
        json.put("pointer", pointer);
        json.put("location", location);
        json.put("tier", tier);
        json.put("before", before);
        json.put("after", after);
        json.put("snippet", snippet);
        json.put("sameTable", sameTable);
        json.put("selected", selectedByDefault());
        return json;
    }
}
