package org.joget.marketplace.fb.saferename;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.joget.apps.app.dao.AppDefinitionDao;
import org.joget.apps.app.dao.DatalistDefinitionDao;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.dao.UserviewDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.DatalistDefinition;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.model.UserviewDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.dao.FormDataDao;
import org.joget.apps.form.model.Element;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.service.FormService;
import org.joget.commons.util.LogUtil;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.model.WorkflowProcess;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Scan, apply, undo and history for one field rename, against an app's stored definitions, its processes and (when
 * asked) other apps, and its form data. Joget objects are used only here; the scanner, planner, renamer, copier,
 * store and the report-only scanners are plain Java and tested alone.
 *
 * Apply: check the plan is still the one the user saw, copy the data (old column kept), save the changed forms,
 * lists and userviews, and keep a record with the definitions as they were, so Undo can put them back. Processes and
 * other apps are never changed; they are reported.
 */
public class RenameService {

    static final int MAX_DEFINITIONS = 2000;
    static final String DATA_COPY = "copy";
    static final String DATA_NONE = "none";
    /** A stand-in new ID for a usage scan, which shows where a field is used and changes nothing. */
    static final String USAGE_STAND_IN = "usage_probe";
    /** The new ID recorded for a deleted field, in the history. */
    static final String DELETED = "(deleted)";

    private final AppDefinition app;
    private final File historyFolder;

    public RenameService(AppDefinition app, String baseDirectory) {
        this.app = app;
        this.historyFolder = RenameStore.folder(baseDirectory, app.getAppId(), app.getVersion().toString());
    }

    /** The app's forms, lists and userviews as the plan reads them. */
    public List<RenameScanner.Owner> owners() {
        return loadOwners(app);
    }

    /** Forms, lists and userviews of one app version, read through JSON load processing (secrets masked). */
    static List<RenameScanner.Owner> loadOwners(AppDefinition appDef) {
        List<RenameScanner.Owner> owners = new ArrayList<>();
        Collection<FormDefinition> forms = formDao().getFormDefinitionList(null, appDef, "name", false, 0, MAX_DEFINITIONS);
        if (forms != null) {
            for (FormDefinition form : forms) {
                JSONObject json = loadJson(form.getJson());
                JSONObject props = json.optJSONObject("properties");
                String table = props == null ? "" : props.optString("tableName");
                owners.add(new RenameScanner.Owner(RenameScanner.KIND_FORM, form.getId(), form.getName(), table, json));
            }
        }
        Collection<DatalistDefinition> lists = datalistDao().getDatalistDefinitionList(null, appDef, "name", false, 0, MAX_DEFINITIONS);
        if (lists != null) {
            for (DatalistDefinition list : lists) {
                owners.add(new RenameScanner.Owner(RenameScanner.KIND_LIST, list.getId(), list.getName(), null, loadJson(list.getJson())));
            }
        }
        Collection<UserviewDefinition> userviews = userviewDao().getUserviewDefinitionList(null, appDef, "name", false, 0, MAX_DEFINITIONS);
        if (userviews != null) {
            for (UserviewDefinition userview : userviews) {
                owners.add(new RenameScanner.Owner(RenameScanner.KIND_USERVIEW, userview.getId(), userview.getName(), null,
                        loadJson(userview.getJson())));
            }
        }
        return owners;
    }

    /**
     * The report-only edits: process definitions of this app, and, when asked, the other published apps that store
     * to the renamed table. Nothing here is changed by a rename.
     */
    public List<Edit> reportOnly(List<RenameScanner.Owner> owners, String formId, String oldId, boolean scanOther) {
        List<Edit> edits = new ArrayList<>();
        RenameScanner.Owner form = RenameScanner.findForm(owners, formId);
        if (form == null) {
            return edits;
        }
        Set<String> sameTable = new HashSet<>();
        for (RenameScanner.Owner owner : owners) {
            if (RenameScanner.KIND_FORM.equals(owner.kind) && form.tableName.equals(owner.tableName)) {
                sameTable.add(owner.id);
            }
        }
        edits.addAll(processEdits(loadPackages(), oldId, form.tableName, sameTable));
        if (scanOther) {
            for (AppDefinition other : otherApps()) {
                edits.addAll(OtherApps.scan(other.getAppId(), other.getName(), loadOwners(other), form.tableName, oldId));
            }
        }
        return edits;
    }

    /** The XPDL text of each process package of this app, read once. */
    private List<String[]> loadPackages() {
        List<String[]> packages = new ArrayList<>();
        Collection<WorkflowProcess> processes = workflowManager().getProcessList(app.getAppId(), app.getVersion().toString());
        if (processes == null) {
            return packages;
        }
        Map<String, WorkflowProcess> seen = new LinkedHashMap<>();
        for (WorkflowProcess process : processes) {
            seen.putIfAbsent(process.getPackageId() + "|" + process.getVersion(), process);
        }
        for (WorkflowProcess process : seen.values()) {
            byte[] content = workflowManager().getPackageContent(process.getPackageId(), process.getVersion());
            String xpdl = content == null ? "" : new String(content, StandardCharsets.UTF_8);
            packages.add(new String[]{process.getPackageId(), process.getName(), xpdl});
        }
        return packages;
    }

    /** Matches in the given process packages (XPDL text). */
    private static List<Edit> processEdits(List<String[]> packages, String oldId, String table, Set<String> sameTable) {
        List<Edit> edits = new ArrayList<>();
        for (String[] pkg : packages) {
            edits.addAll(ProcessScanner.scan(pkg[0], pkg[1], pkg[2], oldId, table, sameTable));
        }
        return edits;
    }

    /** The forms on the renamed form's table, for the hash variable check. */
    private static Set<String> sameTableForms(List<RenameScanner.Owner> owners, RenameScanner.Owner form) {
        Set<String> ids = new HashSet<>();
        for (RenameScanner.Owner owner : owners) {
            if (RenameScanner.KIND_FORM.equals(owner.kind) && form.tableName.equals(owner.tableName)) {
                ids.add(owner.id);
            }
        }
        return ids;
    }

    /**
     * How many uses each field of a form has in this app (forms, lists, userviews and processes). The field picker
     * shows these as badges. Other apps are not counted here.
     */
    public JSONObject fieldCounts(String formId) {
        List<RenameScanner.Owner> owners = owners();
        RenameScanner.Owner form = RenameScanner.findForm(owners, formId);
        if (form == null) {
            throw new IllegalArgumentException("The form was not found.");
        }
        Set<String> sameTable = sameTableForms(owners, form);
        List<String[]> packages = loadPackages();
        JSONObject counts = new JSONObject();
        for (JSONObject field : jsonObjects(RenamePlan.fieldList(form.json))) {
            String id = field.getString("id");
            List<Edit> edits = new ArrayList<>(RenameScanner.scan(owners, formId, id, USAGE_STAND_IN));
            edits.addAll(processEdits(packages, id, form.tableName, sameTable));
            counts.put(id, FieldUsage.uses(edits));
        }
        return counts;
    }

    /**
     * What deleting a field would affect: every use, read-only, with a fingerprint the delete must match. Other apps
     * are included when asked.
     */
    public JSONObject deletePlan(String formId, String fieldId, boolean scanOther) {
        List<RenameScanner.Owner> owners = owners();
        RenameScanner.Owner form = RenameScanner.findForm(owners, formId);
        if (form == null) {
            throw new IllegalArgumentException("The form was not found.");
        }
        if (!RenamePlan.fieldIds(form.json).contains(fieldId)) {
            throw new IllegalArgumentException("The field " + fieldId + " is not on this form.");
        }
        List<Edit> reportOnly = reportOnly(owners, formId, fieldId, scanOther);
        List<Edit> uses = new ArrayList<>(RenameScanner.scan(owners, formId, fieldId, USAGE_STAND_IN));
        uses.addAll(reportOnly);
        JSONArray list = new JSONArray();
        for (Edit edit : uses) {
            if (FieldUsage.isUse(edit)) {
                list.put(new JSONObject().put("tier", edit.tier).put("ownerKind", edit.ownerKind)
                        .put("location", edit.location)
                        .put("text", usageText(edit)));
            }
        }
        return new JSONObject()
                .put("formId", formId)
                .put("formName", form.name)
                .put("fieldId", fieldId)
                .put("uses", list)
                .put("usesCount", list.length())
                .put("fingerprint", RenamePlan.fingerprint(owners, formId, fieldId, DELETED, reportOnly));
    }

    /**
     * Deletes a field from its form. A field still used elsewhere needs acknowledge=true, so the user has seen the
     * list. The data column is kept, and the rename history records the change, so Undo puts the field back.
     */
    public JSONObject delete(String formId, String fieldId, String fingerprint, boolean acknowledge, String user,
            boolean scanOther) throws Exception {
        List<RenameScanner.Owner> owners = owners();
        RenameScanner.Owner form = RenameScanner.findForm(owners, formId);
        if (form == null) {
            throw new IllegalArgumentException("The form was not found.");
        }
        List<Edit> reportOnly = reportOnly(owners, formId, fieldId, scanOther);
        String expected = RenamePlan.fingerprint(owners, formId, fieldId, DELETED, reportOnly);
        if (!expected.equals(fingerprint)) {
            throw new IllegalStateException("The app changed since you looked at this field. Check it again before deleting.");
        }
        List<Edit> uses = new ArrayList<>(RenameScanner.scan(owners, formId, fieldId, USAGE_STAND_IN));
        uses.addAll(reportOnly);
        int count = FieldUsage.uses(uses);
        if (count > 0 && !acknowledge) {
            throw new IllegalStateException("This field is used in " + count + " places. Confirm that they will break, then delete.");
        }
        JSONObject updated = FieldRemover.remove(form.json, fieldId);
        JSONObject record = new JSONObject()
                .put("time", System.currentTimeMillis())
                .put("user", user)
                .put("appId", app.getAppId())
                .put("appVersion", app.getVersion().toString())
                .put("action", "delete")
                .put("formId", formId)
                .put("formName", form.name)
                .put("tableName", form.tableName)
                .put("oldId", fieldId)
                .put("newId", DELETED)
                .put("oldColumn", IdRules.columnOf(fieldId))
                .put("newColumn", "")
                .put("dataMode", DATA_NONE)
                .put("state", RenameStore.APPLIED)
                .put("rowsCopied", 0)
                .put("changes", new JSONArray().put(new JSONObject()
                        .put("kind", form.kind)
                        .put("id", form.id)
                        .put("name", form.name)
                        .put("before", form.json.toString())
                        .put("after", updated.toString())));
        String id = RenameStore.write(historyFolder, record);
        try {
            saveDefinition(RenameScanner.KIND_FORM, formId, updated.toString());
        } catch (RuntimeException e) {
            RenameStore.setState(historyFolder, record, "failed");
            throw e;
        }
        LogUtil.info(RenameService.class.getName(), "Deleted field " + fieldId + " from " + form.name + " by " + user
                + " (" + count + " uses acknowledged)");
        return new JSONObject()
                .put("ok", true)
                .put("id", id)
                .put("deleted", true)
                .put("changed", 1)
                .put("rowsCopied", 0)
                .put("uses", count)
                .put("changes", changeNames(List.of(record.getJSONArray("changes").getJSONObject(0))));
    }

    private static List<JSONObject> jsonObjects(JSONArray array) {
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            list.add(array.getJSONObject(i));
        }
        return list;
    }

    /**
     * The other published apps, excluding this one. Read from the app definition DAO, not AppService.getPublishedApps,
     * which leaves out any app with no userview the current user may run.
     */
    private List<AppDefinition> otherApps() {
        List<AppDefinition> others = new ArrayList<>();
        Collection<AppDefinition> published = appDefinitionDao().findPublishedApps("name", Boolean.FALSE, null, null);
        if (published != null) {
            Set<String> seen = new HashSet<>();
            for (AppDefinition other : published) {
                if (!other.getAppId().equals(app.getAppId()) && seen.add(other.getAppId())) {
                    others.add(other);
                }
            }
        }
        return others;
    }

    /** The plan for renaming a field of a form. */
    public RenamePlan plan(String formId, String oldId, String newId, boolean scanOther) {
        List<RenameScanner.Owner> owners = owners();
        return RenamePlan.build(owners, formId, oldId, newId, reportOnly(owners, formId, oldId, scanOther));
    }

    /**
     * Where a field is used, read-only: every reference the plan would list, with the place and the text. Nothing is
     * changed and no plan is kept.
     */
    public JSONArray usage(String formId, String fieldId, boolean scanOther) {
        List<RenameScanner.Owner> owners = owners();
        if (RenameScanner.findForm(owners, formId) == null) {
            throw new IllegalArgumentException("The form was not found.");
        }
        List<Edit> edits = new ArrayList<>(RenameScanner.scan(owners, formId, fieldId, USAGE_STAND_IN));
        edits.addAll(reportOnly(owners, formId, fieldId, scanOther));
        JSONArray list = new JSONArray();
        for (Edit edit : edits) {
            list.put(new JSONObject().put("tier", edit.tier).put("ownerKind", edit.ownerKind)
                    .put("ownerName", edit.ownerName).put("location", edit.location)
                    .put("text", usageText(edit)));
        }
        return list;
    }

    /**
     * The text shown for a use. A usage scan plans a rename to the stand-in ID, so an exact edit's snippet reads
     * "key: old → stand-in". The stand-in means nothing to the user, so it is cut off, leaving "key: old".
     */
    static String usageText(Edit edit) {
        String text = edit.snippet == null || edit.snippet.isEmpty() ? edit.before : edit.snippet;
        String tail = " → " + edit.after;
        if (Edit.EXACT.equals(edit.tier) && edit.after != null && text.endsWith(tail)) {
            return text.substring(0, text.length() - tail.length());
        }
        return text;
    }

    /**
     * Places that still mention the old ID, in the places this rename relates to: every stored definition and process
     * that names the renamed table, or reads a form on it. Used before the rename (what the plan doesn't change) and
     * after it (what is left). Each hit is a question for the user, not a verdict.
     */
    public JSONArray residue(String formId, String oldId) {
        List<RenameScanner.Owner> owners = owners();
        RenameScanner.Owner form = RenameScanner.findForm(owners, formId);
        if (form == null) {
            throw new IllegalArgumentException("The form was not found.");
        }
        Set<String> sameTableIds = sameTableForms(owners, form);
        List<Residue.Hit> hits = new ArrayList<>();
        for (RenameScanner.Owner owner : owners) {
            if (Residue.relatedOwner(owner, form.tableName, sameTableIds)) {
                hits.addAll(Residue.inDefinitions(List.of(owner), oldId));
            }
        }
        for (String[] pkg : loadPackages()) {
            if (Residue.relatedText(pkg[2], form.tableName, sameTableIds)) {
                hits.addAll(Residue.inProcesses(pkg[0], pkg[1], pkg[2], oldId));
            }
        }
        JSONArray list = new JSONArray();
        for (Residue.Hit hit : hits) {
            list.put(hit.toJson());
        }
        return list;
    }

    /** The data as the plan's page shows it: rows with a value, and whether the new column already holds any. */
    public JSONObject dataCheckJson(RenamePlan plan) throws Exception {
        DataCopier.Result data = dataCheck(plan);
        return new JSONObject()
                .put("table", dataTable(plan.tableName))
                .put("oldColumn", plan.oldColumn())
                .put("newColumn", plan.newColumn())
                .put("withOldValue", data.withOldValue)
                .put("newColumnExists", data.newColumnExists)
                .put("alreadyInNewColumn", data.alreadyInNewColumn);
    }

    /** The data as it stands for a plan: rows with a value, and what's in the new column. */
    public DataCopier.Result dataCheck(RenamePlan plan) throws Exception {
        try (Connection conn = connection()) {
            return DataCopier.check(conn, dataTable(plan.tableName), plan.oldColumn(), plan.newColumn());
        }
    }

    /** The forms as {id, name, table}, for the form list. */
    public static JSONArray forms(List<RenameScanner.Owner> owners) {
        JSONArray list = new JSONArray();
        for (RenameScanner.Owner owner : owners) {
            if (RenameScanner.KIND_FORM.equals(owner.kind)) {
                list.put(new JSONObject().put("id", owner.id).put("name", owner.name).put("table", owner.tableName));
            }
        }
        return list;
    }

    /** The fields of one form, for the field picker. */
    public static JSONArray fields(List<RenameScanner.Owner> owners, String formId) {
        RenameScanner.Owner form = RenameScanner.findForm(owners, formId);
        if (form == null) {
            throw new IllegalArgumentException("The form was not found.");
        }
        return RenamePlan.fieldList(form.json);
    }

    /**
     * Applies the selected edits of a plan. The plan is rebuilt here and must match the fingerprint the user saw.
     * Only applied edits (exact references, ticked text matches) are written.
     */
    public JSONObject apply(String formId, String oldId, String newId, String fingerprint, String dataMode,
            Set<String> selectedKeys, String user, boolean scanOther) throws Exception {
        List<RenameScanner.Owner> owners = owners();
        RenamePlan plan = RenamePlan.build(owners, formId, oldId, newId, reportOnly(owners, formId, oldId, scanOther));
        if (!plan.fingerprint.equals(fingerprint)) {
            throw new IllegalStateException("The app changed since you scanned it. Scan again before applying.");
        }
        if (!plan.canApply()) {
            throw new IllegalStateException(String.join(" ", plan.blocks));
        }
        if (!DATA_COPY.equals(dataMode) && !DATA_NONE.equals(dataMode)) {
            throw new IllegalArgumentException("Choose how to move the data.");
        }

        Map<String, List<Edit>> byOwner = new LinkedHashMap<>();
        for (Edit edit : plan.edits) {
            if (!edit.isApplied() || !selectedKeys.contains(edit.key())) {
                continue;
            }
            byOwner.computeIfAbsent(edit.ownerKind + ":" + edit.ownerId, k -> new ArrayList<>()).add(edit);
        }
        Map<String, RenameScanner.Owner> ownerByKey = new HashMap<>();
        for (RenameScanner.Owner owner : owners) {
            ownerByKey.put(owner.kind + ":" + owner.id, owner);
        }

        // Build the changed definitions first, so a bad edit stops before anything is written
        List<JSONObject> changes = new ArrayList<>();
        for (Map.Entry<String, List<Edit>> entry : byOwner.entrySet()) {
            RenameScanner.Owner owner = ownerByKey.get(entry.getKey());
            JSONObject updated = Renamer.apply(owner.json, entry.getValue());
            changes.add(new JSONObject()
                    .put("kind", owner.kind)
                    .put("id", owner.id)
                    .put("name", owner.name)
                    .put("before", owner.json.toString())
                    .put("after", updated.toString()));
        }

        long copied = 0;
        JSONObject record = new JSONObject()
                .put("time", System.currentTimeMillis())
                .put("user", user)
                .put("appId", app.getAppId())
                .put("appVersion", app.getVersion().toString())
                .put("formId", formId)
                .put("formName", plan.formName)
                .put("tableName", plan.tableName)
                .put("oldId", oldId)
                .put("newId", newId)
                .put("oldColumn", plan.oldColumn())
                .put("newColumn", plan.newColumn())
                .put("dataMode", dataMode)
                .put("state", RenameStore.APPLIED)
                .put("changes", new JSONArray(changes));

        if (DATA_COPY.equals(dataMode)) {
            try (Connection conn = connection()) {
                DataCopier.Result before = DataCopier.check(conn, dataTable(plan.tableName), plan.oldColumn(), plan.newColumn());
                if (before.newColumnExists && before.alreadyInNewColumn > 0) {
                    throw new IllegalStateException("The column " + plan.newColumn() + " already holds "
                            + before.alreadyInNewColumn + " values. Nothing was changed.");
                }
                copied = DataCopier.copy(conn, dataTable(plan.tableName), plan.oldColumn(), plan.newColumn()).copied;
            }
        }
        record.put("rowsCopied", copied);

        // Keep the record first, so Undo can restore whatever gets saved below
        String id = RenameStore.write(historyFolder, record);
        try {
            for (JSONObject change : changes) {
                saveDefinition(change.getString("kind"), change.getString("id"), change.getString("after"));
            }
        } catch (RuntimeException e) {
            for (JSONObject change : changes) {
                try {
                    saveDefinition(change.getString("kind"), change.getString("id"), change.getString("before"));
                } catch (RuntimeException ignored) {
                    LogUtil.error(RenameService.class.getName(), ignored, "Could not restore " + change.optString("name"));
                }
            }
            RenameStore.setState(historyFolder, record, "failed");
            throw e;
        }
        LogUtil.info(RenameService.class.getName(), "Renamed " + oldId + " to " + newId + " on " + plan.formName
                + " by " + user + ": " + changes.size() + " definitions, " + copied + " values copied");

        return new JSONObject()
                .put("ok", true)
                .put("id", id)
                .put("changed", changes.size())
                .put("rowsCopied", copied)
                .put("changes", changeNames(changes));
    }

    /** Puts back the definitions a rename changed. Refuses while any has been edited since, unless forced. */
    public JSONObject undo(String id, boolean force) throws Exception {
        JSONObject record = RenameStore.read(historyFolder, id);
        if (record == null) {
            throw new IllegalArgumentException("That rename was not found.");
        }
        if (RenameStore.UNDONE.equals(record.optString("state"))) {
            throw new IllegalStateException("That rename has already been undone.");
        }
        Map<String, JSONObject> current = new HashMap<>();
        for (RenameScanner.Owner owner : owners()) {
            current.put(owner.kind + ":" + owner.id, owner.json);
        }
        List<JSONObject> changed = RenameStore.changedSince(record, current);
        if (!changed.isEmpty() && !force) {
            return new JSONObject()
                    .put("ok", false)
                    .put("needsForce", true)
                    .put("message", "Changed since the rename: " + String.join(", ", names(changed))
                            + ". Undo again to replace them.")
                    .put("changes", changeNames(changed));
        }
        JSONArray changes = record.getJSONArray("changes");
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            saveDefinition(change.getString("kind"), change.getString("id"), change.getString("before"));
        }
        RenameStore.setState(historyFolder, record, RenameStore.UNDONE);
        String message;
        if ("delete".equals(record.optString("action"))) {
            message = "Put the field back. Its data was never removed.";
        } else if (DATA_COPY.equals(record.optString("dataMode"))) {
            message = "Put back " + changes.length() + " definitions. The new column keeps its values; "
                    + "records saved since the rename are only in the new column.";
        } else {
            message = "Put back " + changes.length() + " definitions. No data was moved by this rename, so there is nothing to put back.";
        }
        return new JSONObject()
                .put("ok", true)
                .put("restored", changes.length())
                .put("message", message);
    }

    /** Recent renames, newest first. */
    public JSONArray history() throws IOException {
        return RenameStore.summaries(historyFolder);
    }

    /** One rename's record, for the report. */
    public JSONObject record(String id) throws IOException {
        return RenameStore.read(historyFolder, id);
    }

    private void saveDefinition(String kind, String id, String json) {
        if (RenameScanner.KIND_FORM.equals(kind)) {
            FormDefinition formDef = formDao().loadById(id, app);
            if (formDef == null) {
                throw new IllegalStateException("The form " + id + " was not found.");
            }
            String stored = PropertyUtil.propertiesJsonStoreProcessing(formDef.getJson(), json);
            formDef.setJson(stored);
            formDef.setName(nameOr(nameOf(kind, json), formDef.getName()));
            formDao().update(formDef);
            Element element = ((FormService) AppUtil.getApplicationContext().getBean("formService")).createElementFromJson(stored);
            if (element instanceof Form) {
                ((FormDataDao) AppUtil.getApplicationContext().getBean("formDataDao")).clearFormCache((Form) element);
            }
        } else if (RenameScanner.KIND_USERVIEW.equals(kind)) {
            UserviewDefinition userview = userviewDao().loadById(id, app);
            if (userview == null) {
                throw new IllegalStateException("The userview " + id + " was not found.");
            }
            userview.setJson(PropertyUtil.propertiesJsonStoreProcessing(userview.getJson(), json));
            userview.setName(nameOr(nameOf(kind, json), userview.getName()));
            userviewDao().update(userview);
        } else {
            DatalistDefinition list = datalistDao().loadById(id, app);
            if (list == null) {
                throw new IllegalStateException("The list " + id + " was not found.");
            }
            list.setJson(PropertyUtil.propertiesJsonStoreProcessing(list.getJson(), json));
            list.setName(nameOr(nameOf(kind, json), list.getName()));
            datalistDao().update(list);
        }
    }

    /**
     * The name a definition's JSON carries: properties.name for a form or userview, name for a list, or "" when there
     * is none. Joget keeps the name column in step with it, so a restore must set both or the column keeps a later edit.
     */
    static String nameOf(String kind, String json) {
        try {
            JSONObject root = new JSONObject(json);
            if (RenameScanner.KIND_LIST.equals(kind)) {
                return root.optString("name", "");
            }
            JSONObject props = root.optJSONObject("properties");
            return props == null ? "" : props.optString("name", "");
        } catch (Exception e) {
            return "";
        }
    }

    private static String nameOr(String name, String fallback) {
        return name == null || name.isEmpty() ? fallback : name;
    }

    private Connection connection() throws Exception {
        return ((DataSource) AppUtil.getApplicationContext().getBean("setupDataSource")).getConnection();
    }

    /** The table that holds a form's data: app_fd_ and the form's table name. */
    static String dataTable(String tableName) {
        return "app_fd_" + tableName;
    }

    private static JSONObject loadJson(String stored) {
        return new JSONObject(PropertyUtil.propertiesJsonLoadProcessing(stored == null ? "{}" : stored));
    }

    private static JSONArray changeNames(List<JSONObject> changes) {
        JSONArray list = new JSONArray();
        for (JSONObject change : changes) {
            list.put(new JSONObject().put("kind", change.optString("kind")).put("id", change.optString("id"))
                    .put("name", change.optString("name")));
        }
        return list;
    }

    private static List<String> names(List<JSONObject> changes) {
        Set<String> names = new LinkedHashSet<>();
        for (JSONObject change : changes) {
            names.add(change.optString("name", change.optString("id")));
        }
        return new ArrayList<>(names);
    }

    static String currentUser() {
        return WorkflowUtil.getCurrentUsername();
    }

    private static AppDefinitionDao appDefinitionDao() {
        return (AppDefinitionDao) AppUtil.getApplicationContext().getBean("appDefinitionDao");
    }

    private static FormDefinitionDao formDao() {
        return (FormDefinitionDao) AppUtil.getApplicationContext().getBean("formDefinitionDao");
    }

    private static DatalistDefinitionDao datalistDao() {
        return (DatalistDefinitionDao) AppUtil.getApplicationContext().getBean("datalistDefinitionDao");
    }

    private static UserviewDefinitionDao userviewDao() {
        return (UserviewDefinitionDao) AppUtil.getApplicationContext().getBean("userviewDefinitionDao");
    }

    private static WorkflowManager workflowManager() {
        return (WorkflowManager) AppUtil.getApplicationContext().getBean("workflowManager");
    }
}
