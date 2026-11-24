# Safe Rename: notes for agents and developers

Safe Rename renames a form field's ID for Joget DX 9 and updates what refers to it: forms, lists, hash variables and SQL text. It shows the impact first, lets the user choose, copies the data to the new column, keeps a backup, and offers Undo. No AI, no external service.

The design is the artifact https://claude.ai/artifact/HZ6EsqpQYfRvRejMC2Gy5G. Phase 1 is built: rename one field, its impact in this form, same-table forms, other forms, lists, hash variable and SQL text matches, copy values (old column kept), apply, history, report and Undo. Phase 2 adds userviews (applied), process definitions and other apps (report only), a read-only "Where is it used?" view, and an other-apps switch. The completion adds use-count badges in the field picker, and a safe delete: it lists the uses, needs confirmation when there are any, keeps the data column, and is undoable through the same history.

## Rules

- **Never save to a Joget server without asking the user first.** The user installs the jars. Build the jar and stop there.
- **Never guess or crack a database password.** Database tests use H2 in memory. Use test values only.
- **If the user rejects a browser action, stop and wait.**
- **All tests must pass before a change is done:** run `~/Desktop/saferename-dev/run-tests.sh`. The tests, `node_modules`, `TESTING.md` and `SAFE_RENAME.md` live there, outside this folder, so the plugin keeps the standard Joget plugin shape (README, LICENSE, CODE_OF_CONDUCT, pom, src/main). Do not put them back here.
- Keep this file current as the code changes.

## Layout

- `pom.xml`: artifact `safe-rename`, version 9.0.0, Java 17, jakarta, no Spring classes at runtime. Package `org.joget.marketplace.fb.saferename`.
- `src/main/java/org/joget/marketplace/fb/saferename/`
  - `SafeRenameInjector`: the UI HTML injector (builder pages only) and the PluginWebSupport service. Admin only, POST only.
  - `RenameService`: the Joget side. Loads forms and lists, builds plans, applies, undoes, keeps history. The only class that uses Joget's DAOs for saving.
  - `RenameScanner`: finds every reference from the JSON catalogue. Pure Java.
  - `RenamePlan`: validation (blocks and warnings), the field list, and the fingerprint that stops an apply if anything changed since the scan.
  - `Renamer`: writes the chosen edits into a copy of a definition. Refuses when a value changed since the scan.
  - `DataCopier`: JDBC. Adds the new column, copies in batches of 5,000 in one transaction, verifies before commit. Never drops a column.
  - `RenameStore`: history files under `app_saferename/<appId>_<version>/`, last 20 kept. Undo notices edits since a rename. Also the text report.
  - `IdRules`: format, reserved names, the 62-character limit (`c_` + id fits MySQL's 64).
  - `Edit`: one change, with a JSON pointer, the tier (exact, review, already-safe, manual, outside) and what it expects to find. Only exact and ticked review edits are applied.
  - `ProcessScanner`: matches in a process package's XPDL text, one report-only (manual) edit per line.
  - `OtherApps`: forms on the renamed table and text naming the column or table, in other published apps. Report only (outside). Runs only when the user turns the switch on.
  - `FieldUsage`: counts uses for the badges and the delete warning (the field's own ID and workflow mappings are not uses).
  - `FieldRemover`: removes one field from a form's JSON, for safe delete.
  - `Residue`: a safety net. Finds whole-word mentions of the old ID (and its `c_` column) in every stored string of the related definitions and process lines. It only reports; the Impact step shows what the plan doesn't change, and the result shows what remains after the apply. Related means the owner is on the renamed table, names it, or reads a same-table form. A hit is a question for the user, not a verdict.
  - `Activator`: registers the injector.
- `src/main/resources/resources/`
  - `saferenameLogic.js`: the browser checks (suggest an ID, validate, default selection, groups, data choice). No DOM. Runs in the browser and in Node.
  - `saferename.js`: the panel. Steps: Rename, Impact, Data, Apply, plus Where is it used, Delete and History. Text from the app is set with `textContent` only. Entry point: a "Rename safely…" link under the ID input of the selected field in the builder's properties panel (no floating button). It reads the form from `CustomBuilder.data.properties.id` and the field from `CustomBuilder.Builder.selectedElData` (and `selectedEl` for the class name).
  - `saferename.css`: layout only (position of the launcher and the dialog). Colours, fonts, buttons and dialogs come from Joget's Design System (`wro/jds.min.css`, Bootstrap 5 with `--jgt-` variables), which the builder page already loads. The plugin does not ship Joget's CSS. The dialog sets the `--jgt-modal-*` variables itself, because the Design System defines them only under `.modal`.
- Tests (outside this folder, in `~/Desktop/saferename-dev/src/test`): JUnit 4 in `java/`, with `SampleApp`, a small app that uses one field in every place the scanner knows, plus places that must not change; Jest in `js/saferenameLogic.test.js`.

## Commands

```bash
~/Desktop/saferename-dev/run-tests.sh   # 80 JUnit tests (H2 for the data copy) and 34 Jest tests
mvn -o clean package # the plugin jar in target/safe-rename-9.0.0.jar
```

Form Layout Manager uses plain `node` with `assert` for its JavaScript. This plugin uses Jest, as the brief asked.

## Joget names: checked against DX 9.1.1

Checked in the jars under `~/joget/joget-enterprise-linux-9.1.1/.../WEB-INF/lib` (`wflow-core-9.1.1.jar`, `jw-enterprise-plugins-9.1.1.jar`), not from memory:

| What | Name in 9.1.1 | Where |
| --- | --- | --- |
| Dependent options | `controlField` | selectBox, checkbox, radio |
| Section rule | `visibilityControl`: a `;`-separated list of field IDs (plus `(` `)`), with `visibilityValue`, `join`, `reverse`, `regex` | section and element properties |
| Duplicate value validator | `fieldId`, with `formDefId` | `org.joget.apps.form.lib.DuplicateValueValidator` |
| Form options binder | `idColumn`, `labelColumn`, `groupingColumn` (`;`-separated), `extraCondition`, form in `formDefId` | `org.joget.apps.form.lib.FormOptionsBinder` |
| Sub form | `parentSubFormId` (field in the parent form), `subFormParentId` (field in the child form, read via `formDefId`) | sub form elements |
| Form data list | JSON keys `columns[].name`, `filters[].name`, `orderBy` (top level), binder `org.joget.apps.datalist.lib.FormRowDataListBinder` with `formDefId` | datalist definitions |
| Hash variable | `#form.<formId>.<fieldId>#` | `FormHashVariable`, prefix `form` |
| Column prefix | `c_` + field ID | `FormDataDao` |
| Form table | `tableName` in the form JSON; data in `app_fd_<tableName>` | form definitions |
| Workflow mapping | `workflowVariable` on the field | field properties |
| Grid options | the grid's `options` are static value/label pairs, not field references | not scanned |

Phase 2, checked in the same jars:

| What | Name in 9.1.1 | Where |
| --- | --- | --- |
| Userview definitions | `UserviewDefinitionDao.getUserviewDefinitionList`, `UserviewDefinition.getJson/setJson`, bean `userviewDefinitionDao` | userview JSON |
| Form menu | `formId`, `fieldPassover` | `org.joget.apps.userview.lib.FormMenu` (the passover separator is not verified; treated as `;` or `,`, review only) |
| Process packages | `WorkflowManager.getProcessList(appId, version)`, `getPackageContent(packageId, version)`, bean `workflowManager` | XPDL bytes, read as text |
| Other apps | `AppDefinitionDao.findPublishedApps(sort, desc, start, rows)`, bean `appDefinitionDao` (used instead of `AppService.getPublishedApps`, which skips apps with no userview the user may run) | published apps |

Not verified: the tool settings inside XPDL (email, database update, BeanShell), which is why process matches are report only.

## How it works

- `RenameService.owners()` reads each form and list with `PropertyUtil.propertiesJsonLoadProcessing`, so secret values are masked as the builder shows them. Saves use `propertiesJsonStoreProcessing`, as Form Layout Manager does.
- A plan is built from those owners. Its fingerprint is a SHA-256 of every owner's JSON plus the rename. `apply` rebuilds the plan and refuses if the fingerprint differs.
- The apply order is: keep a history record, copy the data (old column kept), save changed definitions. If saving a definition fails, the saved ones are restored from their "before" JSON and the history record is marked failed.
- Undo restores each change's "before" JSON. It first compares the current JSON with the "after" JSON the rename left. Anything edited since is listed, and undo waits for the user to confirm it may replace it.
- Scope rules: a field reference counts when its form shares the renamed form's table, or when it names a form on that table (`formDefId`). Other tables are left alone.
- Text (column names, quoted IDs in scripts) counts only for a related owner: a form on the table, a list or other owner that binds to a form on the table (`formDefId`), or an owner whose text names `app_fd_<table>`. Hash variables count only for forms on the table. Processes and other apps follow the same rule: report only when they name the table. This is the fix for the two-table case (`TableScopeTest`).
- Text matches (hash variables, `c_field3` in SQL, quoted IDs in script-like keys such as `bshScript`) are for review and start unticked. The field's own ID edit is always applied.

## Decisions

- Group ID `org.joget.marketplace`, to match Form Layout Manager. The package keeps the `fb` segment from the existing skeleton.
- Compiles against `wflow-core 9.0-SNAPSHOT`, as Form Layout Manager does, because 9.1.1 is not in the local Maven repository. Every API used was checked in the 9.1.1 jars.
- The data copy runs before the definitions are saved. Its check and transaction mean a failed copy changes nothing. The new column can be left behind after a failed definition save, and the old column still works.
- The entry point is in the builder's properties panel, under the ID input of the selected field. A floating button was tried and removed: it sat over the palette and Joget's own buttons. The ID input is found by its value (the selected field's ID) outside the canvas. If the markup differs, nothing is added.

## Known limitations (phase 1)

- **Not run against a real Joget server.** The Joget-facing code (DAOs, `PropertyUtil`, the builder injection, the JSON service) is unrun. Install on a test server first, and do not use it on production data.
- **The data copy is tested on H2 only.** MySQL, PostgreSQL, Oracle and SQL Server are handled by product name in `DataCopier.addColumn`, but untested. Oracle's `VARCHAR2` and SQL Server types are the likeliest to need a fix.
- **Process definitions are report only.** Matches are listed for changing in the process designer. XPDL tool settings are not verified, so nothing is written there.
- **Other apps are report only,** and only when the switch is on. The list comes from `AppDefinitionDao.findPublishedApps`; confirm on a server that it returns every published app, including one with no userview.
- **A refusal is HTTP 200 with `ok:false`.** Joget puts its own `{"error":...}` in front of the body of any other status, which hid the reason. Only 403 (not admin), 404 (app not found) and 405 (not POST) keep their status. The panel's `parseReply` (in `saferenameLogic.js`) reads the plugin's answer even when Joget's text comes first.
- **Usage scans plan to a stand-in ID** (`USAGE_STAND_IN`, "usage_probe"). It must never reach the screen: `RenameService.usageText` cuts the " → stand-in" tail off an exact edit's snippet.
- **The "not scanned" list** (`RenamePlan.NOT_SCANNED`) names only what the scan really doesn't cover: process tool settings (listed, never changed), other apps unless the switch is on, other app versions, API Builder and saved exports. Userviews are scanned, so they aren't on it.
- **The Apply step names what it changes** ("2 forms, 1 list and 1 userview") through `definitionsPhrase`; History shows "Loading…" until it has loaded, not "No renames yet".
- **The undo message** mentions the new column only when the rename copied data (`dataMode` is `copy`).
- **Undo sets the name column too.** `saveDefinition` takes the name from the restored JSON (`RenameService.nameOf`), so a name edited since the rename doesn't survive an undo.
- **Maven offline** can't resolve `wflow-core 9.0-SNAPSHOT` on a machine that doesn't have it. Build a copy of the project with the version set to one you have (for example 9.0.3), and keep the real `pom.xml` as it is.
- **Not scanned yet:** API Builder and integrations, saved exports, and unpublished app versions. The residue check does not look at other app versions either.
- **Residue check is a net, not a proof.** It finds mentions the scanner misses (for example, calculation equations), but only in the related definitions and process packages, and only as text. Anything it can't see is still a gap.
- **The badge is in the field picker, not on the builder canvas.** Drawing it on the canvas needs builder internals that are not verified.
- **Safe delete removes the field from this form only.** Other forms on the same table keep it. Uses are left for the user to fix by hand; the panel says so.
- **Not built yet:** the "records saved in the last 10 minutes" warning, a check for unsaved builder changes (the panel asks the user to save first), the quiet-time suggestion for large tables, and a Joget audit-trail entry (the log has it instead).
- **The open builder** still holds the old ID after a rename. The panel says to reload before editing. Saving the open builder would put the old ID back.
- **Undo leaves the new column** with its values. Records saved after the rename live only in the new column, and the undo message says so.
- **Lists are checked by their JSON**, not by a test list on a server.
