package org.joget.marketplace.fb.saferename;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.UiHtmlInjectorPluginAbstract;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.SetupManager;
import org.joget.plugin.base.PluginWebSupport;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Adds Safe Rename to the form builder and serves its work. The page's script calls the web service, which is
 * POST only and open to administrators only. Every action runs on the server against the stored definitions.
 *
 * Actions (POST, with appId and appVersion):
 *   forms                                   the app's forms: id, name, table
 *   fields        formId                    a form's fields: id, label, type
 *   plan          formId, oldId, newId, scanOther?  the impact, and the data as it stands
 *   apply         formId, oldId, newId, fingerprint, dataMode, selected (JSON array of edit keys), scanOther?
 *   usage         formId, fieldId, scanOther?      where a field is used (read-only)
 *   residue       formId, oldId                    mentions of the old ID the plan doesn't change (before and after)
 *   fieldCounts   formId                           how many uses each field has (for the badges)
 *   deletePlan    formId, fieldId, scanOther?      what deleting a field would affect (read-only)
 *   delete        formId, fieldId, fingerprint, acknowledge?, scanOther?   deletes a field; undoable
 *   undo          id, force?                puts back a rename's definitions
 *   history                                 recent renames
 *   report        id                        the text report of one rename
 */
public class SafeRenameInjector extends UiHtmlInjectorPluginAbstract implements PluginWebSupport {

    private static final Pattern BUILDER = Pattern.compile("/web/console/app/([^/]+)/([^/]+)/form/builder(?:/([^/?#]+))?");

    /** A stamp per install, added to the script and style addresses, so a new jar's files load at once. */
    static final String BUILD = Long.toString(System.currentTimeMillis(), 36);

    @Override
    public String getName() {
        return "SafeRenameInjector";
    }

    @Override
    public String getVersion() {
        return "9.0.0";
    }

    public String getLabel() {
        return "Safe Rename";
    }

    @Override
    public String getDescription() {
        return "Renames a form field's ID and updates everything that refers to it, with the impact shown first, a data copy, and Undo.";
    }

    @Override
    public String[] getInjectUrlPatterns() {
        return new String[]{"/web/console/**"};
    }

    @Override
    public boolean isIncludeForAjaxThemePageSwitching() {
        return true;
    }

    /** The app, version and form in a builder address, or null. */
    static String[] builderOf(String uri) {
        Matcher m = uri == null ? null : BUILDER.matcher(uri);
        if (m == null || !m.find()) {
            return null;
        }
        return new String[]{m.group(1), m.group(2), m.group(3) == null ? "" : m.group(3)};
    }

    static String script(String json) {
        return json.replace("</", "<\\/").replace("<!--", "<\\!--");
    }

    @Override
    public String getHtml(HttpServletRequest request) {
        String uri = (String) request.getAttribute("jakarta.servlet.forward.request_uri");
        if (uri == null) {
            uri = request.getRequestURI();
        }
        String[] builder = builderOf(uri);
        if (builder == null) {
            return "";
        }
        try {
            String base = request.getContextPath() + "/plugin/" + getClassName();
            JSONObject config = new JSONObject()
                    .put("appId", builder[0])
                    .put("appVersion", builder[1])
                    .put("formId", builder[2])
                    .put("service", request.getContextPath() + "/web/json/plugin/" + getClassName() + "/service")
                    .put("canUse", WorkflowUtil.isCurrentUserInRole(WorkflowUtil.ROLE_ADMIN));
            String stamp = "?v=" + BUILD;
            return "<link rel=\"stylesheet\" href=\"" + base + "/saferename.css" + stamp + "\"/>"
                    + "<script>window.SAFE_RENAME_CONFIG=" + script(config.toString()) + ";</script>"
                    + "<script src=\"" + base + "/saferenameLogic.js" + stamp + "\"></script>"
                    + "<script src=\"" + base + "/saferename.js" + stamp + "\"></script>";
        } catch (Exception e) {
            LogUtil.error(getClassName(), e, "Could not build Safe Rename assets");
            return "";
        }
    }

    @Override
    public void webService(HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {
        response.setContentType("application/json;charset=UTF-8");
        JSONObject result = new JSONObject();
        int status = HttpServletResponse.SC_OK;
        try {
            if (!"POST".equalsIgnoreCase(request.getMethod())) {
                status = HttpServletResponse.SC_METHOD_NOT_ALLOWED;
                throw new IllegalArgumentException("Use POST.");
            }
            if (!WorkflowUtil.isCurrentUserInRole(WorkflowUtil.ROLE_ADMIN)) {
                status = HttpServletResponse.SC_FORBIDDEN;
                throw new IllegalArgumentException("Only an administrator can rename fields.");
            }
            AppDefinition appDef = appDefinition(request.getParameter("appId"), request.getParameter("appVersion"));
            if (appDef == null) {
                status = HttpServletResponse.SC_NOT_FOUND;
                throw new IllegalArgumentException("The app was not found.");
            }
            String action = request.getParameter("action");
            RenameService service = new RenameService(appDef, SetupManager.getBaseDirectory());
            if (action == null) {
                throw new IllegalArgumentException("No action was given.");
            }
            switch (action) {
                case "forms":
                    result.put("forms", RenameService.forms(service.owners()));
                    break;
                case "fields":
                    result.put("fields", RenameService.fields(service.owners(), request.getParameter("formId")));
                    break;
                case "plan":
                    RenamePlan plan = service.plan(param(request, "formId"), param(request, "oldId"), param(request, "newId"),
                            scanOther(request));
                    result.put("plan", plan.toJson());
                    try {
                        result.put("data", service.dataCheckJson(plan));
                    } catch (Exception e) {
                        result.put("dataError", "The data could not be checked: " + e.getMessage());
                    }
                    break;
                case "apply":
                    Set<String> keys = new HashSet<>();
                    JSONArray selected = new JSONArray(param(request, "selected"));
                    for (int i = 0; i < selected.length(); i++) {
                        keys.add(selected.getString(i));
                    }
                    result = service.apply(param(request, "formId"), param(request, "oldId"), param(request, "newId"),
                            param(request, "fingerprint"), param(request, "dataMode"), keys, WorkflowUtil.getCurrentUsername(),
                            scanOther(request));
                    break;
                case "undo":
                    result = service.undo(param(request, "id"), "true".equals(request.getParameter("force")));
                    break;
                case "usage":
                    result.put("usage", service.usage(param(request, "formId"), param(request, "fieldId"), scanOther(request)));
                    break;
                case "fieldCounts":
                    result.put("counts", service.fieldCounts(param(request, "formId")));
                    break;
                case "deletePlan":
                    result.put("plan", service.deletePlan(param(request, "formId"), param(request, "fieldId"), scanOther(request)));
                    break;
                case "delete":
                    result = service.delete(param(request, "formId"), param(request, "fieldId"), param(request, "fingerprint"),
                            "true".equals(request.getParameter("acknowledge")), WorkflowUtil.getCurrentUsername(), scanOther(request));
                    break;
                case "residue":
                    result.put("residue", service.residue(param(request, "formId"), param(request, "oldId")));
                    break;
                case "history":
                    result.put("history", service.history());
                    break;
                case "report":
                    JSONObject record = service.record(param(request, "id"));
                    if (record == null) {
                        throw new IllegalArgumentException("That rename was not found.");
                    }
                    result.put("report", RenameStore.report(record));
                    break;
                default:
                    throw new IllegalArgumentException("Unknown action: " + action);
            }
            result.put("ok", result.optBoolean("ok", true));
        } catch (Exception e) {
            // A refusal is an answer, so it stays HTTP 200 with ok:false. Joget puts its own error JSON in front of the
            // body of any other status, which hid the reason. Only access problems (403, 404, 405) keep their status.
            LogUtil.warn(getClassName(), "Safe Rename: " + e.getMessage());
            result = new JSONObject().put("ok", false).put("message", e.getMessage() == null ? "Something went wrong." : e.getMessage());
        }
        response.setStatus(status);
        response.getWriter().write(result.toString());
    }

    /** Other apps are scanned only when the user turns the switch on, as scanning every app takes time. */
    private static boolean scanOther(HttpServletRequest request) {
        return "true".equals(request.getParameter("scanOther"));
    }

    private static String param(HttpServletRequest request, String name) {
        String value = request.getParameter(name);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Missing " + name + ".");
        }
        return value.trim();
    }

    private static AppDefinition appDefinition(String appId, String version) {
        if (appId == null || appId.isEmpty() || version == null || version.isEmpty()) {
            return null;
        }
        AppService appService = (AppService) AppUtil.getApplicationContext().getBean("appService");
        return appService.getAppDefinition(appId, version);
    }
}
