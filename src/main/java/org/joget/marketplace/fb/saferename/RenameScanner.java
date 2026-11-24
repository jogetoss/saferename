package org.joget.marketplace.fb.saferename;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Finds every reference to a field ID in an app's stored definitions (forms and lists), using the catalogue of
 * exact properties and the text patterns. It works on JSON only, so it can be tested without Joget.
 *
 * Exact references are properties whose job is to hold a field ID. A reference only counts when its form shares
 * the renamed form's table, or when it names a form on that table: other forms have their own fields.
 */
public final class RenameScanner {

    /** A stored definition: a form or a list, as its JSON. */
    public static final class Owner {
        public final String kind;
        public final String id;
        public final String name;
        /** The form's table (forms only; null for lists). */
        public final String tableName;
        public final JSONObject json;

        public Owner(String kind, String id, String name, String tableName, JSONObject json) {
            this.kind = kind;
            this.id = id;
            this.name = name;
            this.tableName = tableName;
            this.json = json;
        }
    }

    static final String KIND_FORM = "form";
    static final String KIND_LIST = "datalist";
    static final String KIND_USERVIEW = "userview";

    static final String FORM_CLASS = "org.joget.apps.form.model.Form";
    static final String SECTION_CLASS = "org.joget.apps.form.model.Section";
    static final String COLUMN_CLASS = "org.joget.apps.form.model.Column";
    static final String OPTIONS_BINDER_CLASS = "org.joget.apps.form.lib.FormOptionsBinder";
    static final String VALIDATOR_CLASS = "org.joget.apps.form.lib.DuplicateValueValidator";
    static final String ROW_BINDER_CLASS = "org.joget.apps.datalist.lib.FormRowDataListBinder";
    static final String FORM_MENU_CLASS = "org.joget.apps.userview.lib.FormMenu";
    static final String FIELD_PASSOVER = "fieldPassover";

    /** The property naming a form, on binders and validators. */
    static final String FORM_REF = "formDefId";
    static final String CONTROL_FIELD = "controlField";
    static final String VISIBILITY_CONTROL = "visibilityControl";
    static final String PARENT_SUBFORM = "parentSubFormId";
    static final String SUBFORM_PARENT = "subFormParentId";
    static final String WORKFLOW_VARIABLE = "workflowVariable";
    static final String VALIDATOR_FIELD = "fieldId";
    static final String[] OPTION_COLUMNS = {"idColumn", "labelColumn", "groupingColumn"};

    private static final int SNIPPET_LENGTH = 160;
    /** Keys whose text is code or markup: a quoted ID there is a reference (scripts, HTML and JavaScript, SQL). */
    private static final Pattern SCRIPT_KEY = Pattern.compile(
            "(?i).*(script|bsh|beanshell|code|formula|expression|rule|html|content|header|footer|sql|query|message|body).*");

    private final String formId;
    private final String oldId;
    private final String newId;
    private final String renamedTable;
    private final java.util.Map<String, String> tableOfForm = new java.util.HashMap<>();
    private final Set<String> sameTableForms = new HashSet<>();
    private final List<Edit> edits = new ArrayList<>();

    private RenameScanner(String formId, String oldId, String newId, String renamedTable, List<Owner> owners) {
        this.formId = formId;
        this.oldId = oldId;
        this.newId = newId;
        this.renamedTable = renamedTable;
        for (Owner owner : owners) {
            if (KIND_FORM.equals(owner.kind)) {
                tableOfForm.put(owner.id, owner.tableName);
                if (renamedTable.equals(owner.tableName)) {
                    sameTableForms.add(owner.id);
                }
            }
        }
    }

    /** The form whose field is renamed, found among the owners, or null. */
    public static Owner findForm(List<Owner> owners, String formId) {
        for (Owner owner : owners) {
            if (KIND_FORM.equals(owner.kind) && owner.id.equals(formId)) {
                return owner;
            }
        }
        return null;
    }

    /**
     * Every reference to oldId, to be changed to newId. The renamed form must exist and have a table.
     */
    public static List<Edit> scan(List<Owner> owners, String formId, String oldId, String newId) {
        Owner form = findForm(owners, formId);
        if (form == null || form.tableName == null || form.tableName.isEmpty()) {
            throw new IllegalArgumentException("The form has no table yet. Save it first.");
        }
        RenameScanner scanner = new RenameScanner(formId, oldId, newId, form.tableName, owners);
        for (Owner owner : owners) {
            if (KIND_FORM.equals(owner.kind)) {
                scanner.scanForm(owner);
            } else if (KIND_USERVIEW.equals(owner.kind)) {
                scanner.scanUserview(owner);
            } else {
                scanner.scanList(owner);
            }
            scanner.scanText(owner);
        }
        return scanner.edits;
    }

    /** Escapes one key for a JSON pointer. */
    static String escape(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }

    /** The table of the form an ID names, or null when there's no such form. */
    private String tableOf(String targetFormId) {
        return targetFormId == null ? null : tableOfForm.get(targetFormId);
    }

    /** True when a property naming a form (or the owner's own form, if none) points at the renamed table. */
    private boolean targetsRenamedTable(JSONObject properties, Owner owner) {
        String target = properties == null ? "" : properties.optString(FORM_REF, "");
        if (target.isEmpty() && KIND_FORM.equals(owner.kind)) {
            target = owner.id;
        }
        return renamedTable.equals(tableOf(target));
    }

    /** Walks a form, applying the form rules to every element with properties. */
    private void scanForm(Owner owner) {
        walkForm(owner.json, "", owner);
    }

    private void walkForm(Object node, String pointer, Owner owner) {
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                walkForm(array.opt(i), pointer + "/" + i, owner);
            }
        } else if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            JSONObject props = obj.optJSONObject("properties");
            if (props != null && !pointer.isEmpty()) {
                checkElement(obj, props, pointer, owner);
            }
            for (String key : obj.keySet()) {
                walkForm(obj.opt(key), pointer + "/" + escape(key), owner);
            }
        }
    }

    private void checkElement(JSONObject obj, JSONObject props, String pointer, Owner owner) {
        String className = obj.optString("className");
        String propsPointer = pointer + "/properties";
        boolean onTable = sameTableForms.contains(owner.id);
        boolean isField = !FORM_CLASS.equals(className) && !SECTION_CLASS.equals(className) && !COLUMN_CLASS.equals(className);

        // The field itself, on this form and on other forms sharing its table
        if (isField && oldId.equals(props.optString("id")) && onTable) {
            boolean main = owner.id.equals(formId);
            addExact(owner, propsPointer + "/id", "id", props.optString("id"), newId,
                    (main ? "This form" : "Same table, " + owner.name) + " · this field's ID");
            if (props.has(WORKFLOW_VARIABLE) && !props.optString(WORKFLOW_VARIABLE).isEmpty()) {
                String v = props.optString(WORKFLOW_VARIABLE);
                edits.add(new Edit(owner.kind, owner.id, owner.name, propsPointer + "/" + WORKFLOW_VARIABLE,
                        "Workflow variable " + v, Edit.ALREADY_SAFE, v, v, "Kept on the field, nothing to change", false));
            }
        }

        if (onTable && oldId.equals(props.optString(CONTROL_FIELD))) {
            addExact(owner, propsPointer + "/" + CONTROL_FIELD, CONTROL_FIELD, oldId, newId,
                    locationOf(owner) + " · depends on");
        }

        if (onTable && props.has(VISIBILITY_CONTROL)) {
            String value = props.optString(VISIBILITY_CONTROL);
            String replaced = replaceTokens(value, oldId, newId);
            if (!replaced.equals(value)) {
                addExact(owner, propsPointer + "/" + VISIBILITY_CONTROL, VISIBILITY_CONTROL, value, replaced,
                        locationOf(owner) + " · show or hide rule");
            }
        }

        if (OPTIONS_BINDER_CLASS.equals(className) && targetsRenamedTable(props, owner)) {
            for (String column : OPTION_COLUMNS) {
                String value = props.optString(column);
                String replaced = replaceTokens(value, oldId, newId);
                if (!replaced.equals(value)) {
                    addExact(owner, propsPointer + "/" + column, column, value, replaced,
                            locationOf(owner) + " · options binder");
                }
            }
        }

        if (VALIDATOR_CLASS.equals(className) && targetsRenamedTable(props, owner)
                && oldId.equals(props.optString(VALIDATOR_FIELD))) {
            addExact(owner, propsPointer + "/" + VALIDATOR_FIELD, VALIDATOR_FIELD, oldId, newId,
                    locationOf(owner) + " · duplicate value check");
        }

        if (props.has(PARENT_SUBFORM) && onTable && oldId.equals(props.optString(PARENT_SUBFORM))) {
            addExact(owner, propsPointer + "/" + PARENT_SUBFORM, PARENT_SUBFORM, oldId, newId,
                    locationOf(owner) + " · sub form link");
        }

        if (props.has(SUBFORM_PARENT) && targetsRenamedTable(props, owner)
                && oldId.equals(props.optString(SUBFORM_PARENT))) {
            addExact(owner, propsPointer + "/" + SUBFORM_PARENT, SUBFORM_PARENT, oldId, newId,
                    locationOf(owner) + " · sub form link");
        }
    }

    /** The lists: a form-row list whose form is on the renamed table names its columns, filters and sort by ID. */
    private void scanList(Owner owner) {
        JSONObject binder = owner.json.optJSONObject("binder");
        if (binder == null || !ROW_BINDER_CLASS.equals(binder.optString("className"))
                || !targetsRenamedTable(binder.optJSONObject("properties"), owner)) {
            return;
        }
        JSONArray columns = owner.json.optJSONArray("columns");
        if (columns != null) {
            for (int i = 0; i < columns.length(); i++) {
                JSONObject column = columns.optJSONObject(i);
                if (column != null && oldId.equals(column.optString("name"))) {
                    addExact(owner, "/columns/" + i + "/name", "name", oldId, newId,
                            "Column " + (i + 1) + " · " + column.optString("label", column.optString("name")));
                }
            }
        }
        JSONArray filters = owner.json.optJSONArray("filters");
        if (filters != null) {
            for (int i = 0; i < filters.length(); i++) {
                JSONObject filter = filters.optJSONObject(i);
                if (filter != null && oldId.equals(filter.optString("name"))) {
                    addExact(owner, "/filters/" + i + "/name", "name", oldId, newId,
                            "Filter " + (i + 1) + " · " + filter.optString("label", filter.optString("name")));
                }
            }
        }
        if (oldId.equals(owner.json.optString("orderBy"))) {
            addExact(owner, "/orderBy", "orderBy", oldId, newId, "Sort order");
        }
    }

    /**
     * Userview menus: a form menu's field passover names fields of the form it opens. The separator is not verified
     * in DX 9.1.1, so these are review items: the value is shown and the user decides.
     */
    private void scanUserview(Owner owner) {
        walkUserview(owner.json, "", owner);
    }

    private void walkUserview(Object node, String pointer, Owner owner) {
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                walkUserview(array.opt(i), pointer + "/" + i, owner);
            }
        } else if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            JSONObject props = obj.optJSONObject("properties");
            if (props != null && FORM_MENU_CLASS.equals(obj.optString("className")) && props.has(FIELD_PASSOVER)
                    && renamedTable.equals(tableOf(props.optString("formId")))) {
                String value = props.optString(FIELD_PASSOVER);
                String replaced = replaceAnySeparator(value, oldId, newId);
                if (!replaced.equals(value)) {
                    edits.add(new Edit(owner.kind, owner.id, owner.name, pointer + "/properties/" + FIELD_PASSOVER,
                            locationOf(owner) + " · form menu passes this field", Edit.REVIEW, value, replaced,
                            FIELD_PASSOVER + ": " + value, false));
                }
            }
            for (String key : obj.keySet()) {
                walkUserview(obj.opt(key), pointer + "/" + escape(key), owner);
            }
        }
    }

    /** Replaces whole-token matches of oldId in a list separated by ";" or ",". */
    static String replaceAnySeparator(String value, String oldId, String newId) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String[] tokens = value.split("(?<=[;,])|(?=[;,])", -1);
        for (int i = 0; i < tokens.length; i++) {
            if (tokens[i].trim().equals(oldId)) {
                tokens[i] = tokens[i].replace(oldId, newId);
            }
        }
        return String.join("", tokens);
    }

    /** Text: hash variables, SQL column names and quoted IDs in script text. Shown for review. */
    private void scanText(Owner owner) {
        // An owner is related when it is on the table, or any of its text names the table. Its column references then apply.
        inScope = ownerInScope(owner) || tableMention().matcher(owner.json.toString()).find()
                || bindsToTable(owner);
        walkText(owner.json, "", "", owner);
    }

    private void walkText(Object node, String pointer, String key, Owner owner) {
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                walkText(array.opt(i), pointer + "/" + i, key, owner);
            }
        } else if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            for (String k : obj.keySet()) {
                walkText(obj.opt(k), pointer + "/" + escape(k), k, owner);
            }
        } else if (node instanceof String) {
            String text = (String) node;
            // Column names and quoted IDs count only where the owner is related to the renamed table (see scanText).
            // Anything else (another table's forms and lists, a userview, a process) is left alone.
            boolean columnsApply = inScope;
            String updated = replaceText(text, key != null && SCRIPT_KEY.matcher(key).matches(), columnsApply);
            if (!updated.equals(text)) {
                edits.add(new Edit(owner.kind, owner.id, owner.name, pointer, locationOf(owner) + " · " + textLabel(text),
                        Edit.REVIEW, text, updated, snippetAround(text), sameTableForms.contains(owner.id)));
            }
        }
    }

    private String textLabel(String text) {
        if (hashPattern().matcher(text).find()) {
            return "hash variable";
        }
        if (sqlPattern().matcher(text).find()) {
            return "SQL column";
        }
        return "script text";
    }

    /** Hash variables: #form.formId.oldId# where formId is on the renamed table. */
    private Pattern hashPattern() {
        return Pattern.compile("#form\\.([A-Za-z0-9_\\-]+)\\." + Pattern.quote(oldId) + "#");
    }

    private Pattern sqlPattern() {
        return Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(IdRules.columnOf(oldId)) + "(?![A-Za-z0-9_])");
    }

    /** Whether the owner is related to the renamed table. Set per owner by scanText. */
    private boolean inScope;

    /** The owner's own table: the form's, or the one its list's form stores to. */
    private boolean ownerInScope(Owner owner) {
        if (KIND_FORM.equals(owner.kind)) {
            return sameTableForms.contains(owner.id);
        }
        if (KIND_LIST.equals(owner.kind)) {
            JSONObject binder = owner.json.optJSONObject("binder");
            return binder != null && ROW_BINDER_CLASS.equals(binder.optString("className"))
                    && targetsRenamedTable(binder.optJSONObject("properties"), owner);
        }
        return false;
    }

    /**
     * Whether the owner reads a form on the renamed table through a binder (formDefId), such as an options binder with
     * an extra condition, which runs against that form's data.
     */
    private boolean bindsToTable(Owner owner) {
        String json = owner.json.toString();
        for (String id : sameTableForms) {
            if (json.contains("\"" + FORM_REF + "\":\"" + id + "\"")) {
                return true;
            }
        }
        return false;
    }

    /** The text names the renamed table, as app_fd_ and its name. */
    private Pattern tableMention() {
        return Pattern.compile("(?<![A-Za-z0-9_])app_fd_" + Pattern.quote(renamedTable) + "(?![A-Za-z0-9_])");
    }

    private String replaceText(String text, boolean scriptKey, boolean columnsApply) {
        String result = text;
        Matcher hash = hashPattern().matcher(result);
        StringBuffer sb = new StringBuffer();
        while (hash.find()) {
            String target = hash.group(1);
            String replacement = sameTableForms.contains(target)
                    ? "#form." + target + "." + newId + "#" : hash.group(0);
            hash.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        hash.appendTail(sb);
        result = sb.toString();

        if (!columnsApply) {
            return result;
        }
        result = sqlPattern().matcher(result).replaceAll(Matcher.quoteReplacement(IdRules.columnOf(newId)));
        if (scriptKey) {
            result = result.replace("\"" + oldId + "\"", "\"" + newId + "\"")
                    .replace("'" + oldId + "'", "'" + newId + "'");
        }
        return result;
    }

    /** Replaces whole-token matches of oldId in a ";"-separated list, leaving parentheses and operators alone. */
    static String replaceTokens(String value, String oldId, String newId) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String[] tokens = value.split(";", -1);
        for (int i = 0; i < tokens.length; i++) {
            if (tokens[i].equals(oldId)) {
                tokens[i] = newId;
            }
        }
        return String.join(";", tokens);
    }

    private String locationOf(Owner owner) {
        if (KIND_LIST.equals(owner.kind)) {
            return "List " + owner.name;
        }
        if (KIND_USERVIEW.equals(owner.kind)) {
            return "Userview " + owner.name;
        }
        return (owner.id.equals(formId) ? "This form" : "Form " + owner.name);
    }

    private void addExact(Owner owner, String pointer, String key, String before, String after, String location) {
        boolean sameTable = sameTableForms.contains(owner.id) && !owner.id.equals(formId);
        edits.add(new Edit(owner.kind, owner.id, owner.name, pointer, location, Edit.EXACT, before, after,
                key + ": " + before + " → " + after, sameTable));
    }

    /** The line of text around the first match, cut to a readable length. */
    String snippetAround(String text) {
        Matcher m = Pattern.compile("(" + hashPattern().pattern() + ")|(" + sqlPattern().pattern() + ")").matcher(text);
        int at = m.find() ? m.start() : 0;
        int from = Math.max(0, text.lastIndexOf('\n', at) + 1);
        int to = text.indexOf('\n', at);
        if (to < 0) {
            to = text.length();
        }
        String line = text.substring(from, to).trim();
        return line.length() > SNIPPET_LENGTH ? line.substring(0, SNIPPET_LENGTH) + "…" : line;
    }

}
