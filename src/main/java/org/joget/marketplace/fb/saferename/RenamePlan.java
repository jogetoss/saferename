package org.joget.marketplace.fb.saferename;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The impact of renaming one field: every reference found, what stops the rename, what to know first, and what
 * the scan could not check yet. A plan is built from the stored definitions; the fingerprint identifies them, so
 * an apply refuses when anything changed after the scan.
 */
public final class RenamePlan {

    /** What the scan does not cover, shown on every plan so nobody assumes it was checked. */
    static final List<String> NOT_SCANNED = Collections.unmodifiableList(Arrays.asList(
            "Process tool settings (email, database update, BeanShell): read as text and listed, never changed",
            "Other apps, unless \"Also check other apps\" is on",
            "Other versions of this app",
            "API Builder, integrations and saved exports"));

    public final String formId;
    public final String formName;
    public final String tableName;
    public final String oldId;
    public final String newId;
    public final List<String> blocks = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();
    public final List<Edit> edits;
    public final String fingerprint;
    /** The forms that store to the renamed table: the only ones the rename changes. */
    public final List<String> formsOnTable = new ArrayList<>();
    /** How many forms store to other tables. The rename does not change them. */
    public int formsElsewhere;

    private RenamePlan(String formId, String formName, String tableName, String oldId, String newId,
            List<Edit> edits, String fingerprint) {
        this.formId = formId;
        this.formName = formName;
        this.tableName = tableName;
        this.oldId = oldId;
        this.newId = newId;
        this.edits = edits;
        this.fingerprint = fingerprint;
    }

    public String oldColumn() {
        return IdRules.columnOf(oldId);
    }

    public String newColumn() {
        return IdRules.columnOf(newId);
    }

    public boolean canApply() {
        return blocks.isEmpty();
    }

    /** Builds the plan. Throws IllegalArgumentException when the form or field doesn't exist. */
    public static RenamePlan build(List<RenameScanner.Owner> owners, String formId, String oldId, String newId) {
        return build(owners, formId, oldId, newId, new ArrayList<>());
    }

    /**
     * Builds the plan with report-only edits (processes, other apps) added to the scanned ones. Those are listed,
     * never applied, and count toward the fingerprint so a change to them also stops an apply.
     */
    public static RenamePlan build(List<RenameScanner.Owner> owners, String formId, String oldId, String newId,
            List<Edit> reportOnly) {
        RenameScanner.Owner form = RenameScanner.findForm(owners, formId);
        if (form == null) {
            throw new IllegalArgumentException("The form was not found.");
        }
        if (!fieldIds(form.json).contains(oldId)) {
            throw new IllegalArgumentException("The field " + oldId + " is not on this form.");
        }
        List<Edit> edits = new ArrayList<>(RenameScanner.scan(owners, formId, oldId, newId));
        edits.addAll(reportOnly);
        RenamePlan plan = new RenamePlan(formId, form.name, form.tableName, oldId, newId, edits,
                fingerprint(owners, formId, oldId, newId, reportOnly));

        String problem = IdRules.problem(oldId, newId);
        if (problem != null) {
            plan.blocks.add(problem);
        }
        for (RenameScanner.Owner owner : owners) {
            if (RenameScanner.KIND_FORM.equals(owner.kind) && form.tableName.equals(owner.tableName)
                    && !owner.id.equals(formId) && newId != null && fieldIds(owner.json).contains(newId)) {
                plan.blocks.add("\"" + newId + "\" is already a field on " + owner.name + ", which stores to the same table.");
            }
        }
        if (fieldIds(form.json).contains(newId) && !oldId.equals(newId)) {
            plan.blocks.add("\"" + newId + "\" is already a field on this form.");
        }
        if (IdRules.caseOnlyChange(oldId, newId)) {
            plan.warnings.add("Only the case changes. On MySQL the column name ignores case, so the values stay where they are and nothing is copied.");
        }
        plan.warnings.add("Forms on the same table are renamed together, so they keep sharing one column.");
        for (RenameScanner.Owner owner : owners) {
            if (RenameScanner.KIND_FORM.equals(owner.kind)) {
                if (form.tableName.equals(owner.tableName)) {
                    plan.formsOnTable.add(owner.name);
                } else {
                    plan.formsElsewhere++;
                }
            }
        }
        return plan;
    }

    /** The fields of a form, in order, as {id, label, type} for the field picker. */
    public static JSONArray fieldList(JSONObject form) {
        JSONArray list = new JSONArray();
        collectFields(form, list, true);
        return list;
    }

    private static void collectFields(Object node, JSONArray list, boolean root) {
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                collectFields(array.opt(i), list, false);
            }
        } else if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            String className = obj.optString("className");
            JSONObject props = obj.optJSONObject("properties");
            boolean field = !root && props != null && !RenameScanner.FORM_CLASS.equals(className)
                    && !RenameScanner.SECTION_CLASS.equals(className) && !RenameScanner.COLUMN_CLASS.equals(className);
            if (field && !props.optString("id").isEmpty()) {
                list.put(new JSONObject().put("id", props.optString("id"))
                        .put("label", props.optString("label", props.optString("id")))
                        .put("type", className.substring(className.lastIndexOf('.') + 1)));
            }
            for (String key : obj.keySet()) {
                collectFields(obj.opt(key), list, false);
            }
        }
    }

    /** IDs of the fields (not sections, columns or the form) in a form's JSON. */
    static java.util.Set<String> fieldIds(JSONObject form) {
        java.util.Set<String> ids = new java.util.HashSet<>();
        collectFieldIds(form, ids, true);
        return ids;
    }

    private static void collectFieldIds(Object node, java.util.Set<String> ids, boolean root) {
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                collectFieldIds(array.opt(i), ids, false);
            }
        } else if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            String className = obj.optString("className");
            JSONObject props = obj.optJSONObject("properties");
            boolean field = !root && props != null && !RenameScanner.FORM_CLASS.equals(className)
                    && !RenameScanner.SECTION_CLASS.equals(className) && !RenameScanner.COLUMN_CLASS.equals(className);
            if (field && !props.optString("id").isEmpty()) {
                ids.add(props.optString("id"));
            }
            for (String key : obj.keySet()) {
                collectFieldIds(obj.opt(key), ids, false);
            }
        }
    }

    /** A hash of the stored definitions the plan was made from, and the rename itself. */
    static String fingerprint(List<RenameScanner.Owner> owners, String formId, String oldId, String newId, List<Edit> reportOnly) {
        TreeMap<String, String> sorted = new TreeMap<>();
        for (RenameScanner.Owner owner : owners) {
            sorted.put(owner.kind + ":" + owner.id, owner.json.toString());
        }
        StringBuilder text = new StringBuilder(formId).append('|').append(oldId).append('|').append(newId);
        for (java.util.Map.Entry<String, String> entry : sorted.entrySet()) {
            text.append('\n').append(entry.getKey()).append('\n').append(entry.getValue());
        }
        for (Edit edit : reportOnly) {
            text.append('\n').append(edit.key()).append('\n').append(edit.snippet);
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        json.put("formId", formId);
        json.put("formName", formName);
        json.put("tableName", tableName);
        json.put("oldId", oldId);
        json.put("newId", newId);
        json.put("oldColumn", oldColumn());
        json.put("newColumn", newColumn());
        json.put("fingerprint", fingerprint);
        json.put("canApply", canApply());
        json.put("blocks", new JSONArray(blocks));
        json.put("warnings", new JSONArray(warnings));
        json.put("notScanned", new JSONArray(NOT_SCANNED));
        JSONArray items = new JSONArray();
        int exact = 0;
        int review = 0;
        int safe = 0;
        int manual = 0;
        int outside = 0;
        for (Edit edit : edits) {
            items.put(edit.toJson());
            if (Edit.EXACT.equals(edit.tier)) {
                exact++;
            } else if (Edit.REVIEW.equals(edit.tier)) {
                review++;
            } else if (Edit.MANUAL.equals(edit.tier)) {
                manual++;
            } else if (Edit.OUTSIDE.equals(edit.tier)) {
                outside++;
            } else {
                safe++;
            }
        }
        json.put("manualCount", manual);
        json.put("scope", new JSONObject()
                .put("table", "app_fd_" + tableName)
                .put("formsOnTable", new JSONArray(formsOnTable))
                .put("formsElsewhere", formsElsewhere));
        json.put("outsideCount", outside);
        json.put("edits", items);
        json.put("exactCount", exact);
        json.put("reviewCount", review);
        json.put("alreadySafeCount", safe);
        return json;
    }
}
