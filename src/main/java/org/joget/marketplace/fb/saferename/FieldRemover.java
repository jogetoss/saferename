package org.joget.marketplace.fb.saferename;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Removes one field from a form's JSON, for a safe delete. Sections and columns are kept; the field's data column is
 * not touched, so nothing is lost and Undo can put the field back.
 */
public final class FieldRemover {

    private FieldRemover() {
    }

    /** A copy of the form without the field. Throws IllegalArgumentException when the field isn't on the form. */
    public static JSONObject remove(JSONObject form, String fieldId) {
        JSONObject copy = new JSONObject(form.toString());
        if (!removeFrom(copy, fieldId)) {
            throw new IllegalArgumentException("The field " + fieldId + " is not on this form.");
        }
        return copy;
    }

    private static boolean removeFrom(Object node, String fieldId) {
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                Object child = array.opt(i);
                if (child instanceof JSONObject && isField((JSONObject) child, fieldId)) {
                    array.remove(i);
                    return true;
                }
                if (removeFrom(child, fieldId)) {
                    return true;
                }
            }
        } else if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            for (String key : obj.keySet()) {
                if (removeFrom(obj.opt(key), fieldId)) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isField(JSONObject obj, String fieldId) {
        String className = obj.optString("className");
        JSONObject props = obj.optJSONObject("properties");
        return props != null && fieldId.equals(props.optString("id"))
                && !RenameScanner.FORM_CLASS.equals(className)
                && !RenameScanner.SECTION_CLASS.equals(className)
                && !RenameScanner.COLUMN_CLASS.equals(className);
    }
}
