/*
 * Safe Rename panel for the form builder. Five steps: Rename, Impact, Data, Apply, and History, plus the read-only
 * usage view and the safe delete. Every change is made by the server (saferename web service); this script shows the
 * plan and sends the user's choices.
 *
 * Look: Joget's own Design System classes (Bootstrap 5 with the jgt variables), which the builder page already loads.
 * Nothing here sets colours or fonts, so the panel follows the builder's theme.
 * Text from the app is always set with textContent, never as HTML.
 */
(function () {
    "use strict";

    var cfg = window.SAFE_RENAME_CONFIG || {};
    var L = window.SafeRenameLogic;
    if (!L || !cfg.service || !cfg.canUse) {
        return;
    }

    var state = {
        step: "rename",
        forms: [],
        fields: [],
        formId: cfg.formId || "",
        oldId: "",
        newId: "",
        fromBuilder: false,
        plan: null,
        residue: [],
        afterResidue: null,
        dataCheck: null,
        dataError: "",
        selection: {},
        dataMode: "copy",
        result: null,
        usage: null,
        counts: {},
        deletePlan: null,
        deleteAck: false,
        history: null,
        scanOther: false,
        busy: false,
        message: "",
        messageKind: ""
    };

    var overlay = null;

    /* ---------- DOM helpers ---------- */

    function el(tag, attrs, children) {
        var node = document.createElement(tag);
        Object.keys(attrs || {}).forEach(function (key) {
            var value = attrs[key];
            if (key === "class") {
                node.className = value;
            } else if (key === "text") {
                node.textContent = value;
            } else if (key.indexOf("on") === 0) {
                node.addEventListener(key.slice(2), value);
            } else if (value === true) {
                node.setAttribute(key, "");
            } else if (value !== false && value !== null && value !== undefined) {
                node.setAttribute(key, value);
            }
        });
        (children || []).forEach(function (child) {
            if (child !== null && child !== undefined && child !== false) {
                node.appendChild(typeof child === "string" ? document.createTextNode(child) : child);
            }
        });
        return node;
    }

    function button(label, onclick, variant, disabled, extraClass) {
        return el("button", {
            type: "button",
            class: "btn btn-" + (variant || "outline-secondary") + (extraClass ? " " + extraClass : ""),
            text: label,
            disabled: disabled ? true : false,
            onclick: onclick
        });
    }

    function alertBox(kind, text) {
        return el("div", { class: "alert alert-" + kind + " py-2 small mb-3", role: "alert", text: text });
    }

    var TIER_BADGE = {
        "exact": "bg-success",
        "review": "bg-warning text-dark",
        "already-safe": "bg-secondary",
        "manual": "bg-info text-dark",
        "outside": "bg-dark"
    };

    function tierBadge(tier) {
        return el("span", { class: "badge " + (TIER_BADGE[tier] || "bg-secondary") + " align-self-start", text: L.tierLabel(tier) });
    }

    /* ---------- builder and server ---------- */

    /**
     * The element selected in the form builder, as {className, id}, or null when the builder isn't reachable.
     * The builder keeps the selected element's properties in selectedElData; its element carries the class name.
     */
    function builderSelection() {
        try {
            var B = window.CustomBuilder && CustomBuilder.Builder;
            if (!B || !B.selectedEl) {
                return null;
            }
            var node = B.selectedEl;
            var data = B.selectedElData || (window.jQuery ? jQuery(node).data("data") : null) || {};
            return {
                className: (node.getAttribute && node.getAttribute("data-cbuilder-classname")) || "",
                id: (data.properties && data.properties.id) || ""
            };
        } catch (e) {
            return null;
        }
    }

    /** The ID of the form open in the builder, or "" when it isn't known. */
    function formIdFromBuilder() {
        var d = window.CustomBuilder && CustomBuilder.data;
        return (d && d.properties && d.properties.id) || "";
    }

    /** Calls the web service. Rejects with the server's message when the call is refused. */
    function call(action, params) {
        var body = new URLSearchParams();
        body.append("appId", cfg.appId);
        body.append("appVersion", cfg.appVersion);
        body.append("action", action);
        Object.keys(params || {}).forEach(function (key) {
            body.append(key, params[key]);
        });
        // Joget's CSRF token goes with the POST when the page has one, as Form Layout Manager sends it
        var cm = window.ConnectionManager;
        if (cm && cm.tokenName && cm.tokenValue) {
            body.append(cm.tokenName, cm.tokenValue);
        }
        return fetch(cfg.service, {
            method: "POST",
            credentials: "same-origin",
            headers: { "Content-Type": "application/x-www-form-urlencoded;charset=UTF-8", "Accept": "application/json" },
            body: body
        }).then(function (response) {
            return response.text().then(function (text) {
                return L.parseReply(text, response.status);
            });
        }).then(function (json) {
            if (json.ok === false) {
                var error = new Error(json.message || "Something went wrong.");
                error.data = json;
                throw error;
            }
            return json;
        });
    }

    function scanOtherValue() {
        return state.scanOther ? "true" : "false";
    }

    function setMessage(text, kind) {
        state.message = text || "";
        state.messageKind = kind || "";
    }

    function run(task) {
        state.busy = true;
        setMessage("", "");
        render();
        return task().then(function () {
            state.busy = false;
            render();
        }, function (error) {
            state.busy = false;
            setMessage(error.message, "danger");
            render();
        });
    }

    function formName(id) {
        var match = state.forms.filter(function (f) { return f.id === id; })[0];
        return match ? match.name : id;
    }

    function loadForms() {
        return call("forms", {}).then(function (json) {
            state.forms = json.forms || [];
            var ids = state.forms.map(function (f) { return f.id; });
            var wanted = formIdFromBuilder() || cfg.formId;
            if (wanted && ids.indexOf(wanted) !== -1) {
                state.formId = wanted;
            } else if (ids.indexOf(state.formId) === -1 && ids.length) {
                state.formId = ids[0];
            }
            return loadFields();
        });
    }

    function loadFields() {
        if (!state.formId) {
            state.fields = [];
            return Promise.resolve();
        }
        return call("fields", { formId: state.formId }).then(function (json) {
            state.fields = json.fields || [];
            var ids = state.fields.map(function (f) { return f.id; });
            if (state.fields.length && ids.indexOf(state.oldId) === -1) {
                state.oldId = state.fields[0].id;
                state.fromBuilder = false;
            }
            state.newId = "";
            // The use counts are a convenience: if counting fails, the picker still works
            return call("fieldCounts", { formId: state.formId }).then(function (counted) {
                state.counts = counted.counts || {};
            }, function () {
                state.counts = {};
            });
        });
    }

    function findPlan() {
        return call("plan", { formId: state.formId, oldId: state.oldId, newId: state.newId, scanOther: scanOtherValue() }).then(function (json) {
            state.plan = json.plan;
            var covered = (state.plan.edits || []).map(function (e) { return e.key; });
            return loadResidue().then(function (hits) {
                state.residue = hits.filter(function (h) { return covered.indexOf(h.key) === -1; });
                return json;
            });
        }).then(function (json) {
            state.dataCheck = json.data || null;
            state.dataError = json.dataError || "";
            state.selection = L.defaultSelection(state.plan.edits || []);
            state.dataMode = L.dataChoice(state.dataCheck).canCopy ? "copy" : "none";
            state.result = null;
            state.afterResidue = null;
            state.step = "impact";
        });
    }

    /** Mentions of the old ID the plan doesn't change. Soft: if the check fails, the rename still works without it. */
    function loadResidue() {
        return call("residue", { formId: state.formId, oldId: state.oldId }).then(function (json) {
            return json.residue || [];
        }, function () {
            return [];
        });
    }

    function findUsage() {
        return call("usage", { formId: state.formId, fieldId: state.oldId, scanOther: scanOtherValue() }).then(function (json) {
            state.usage = json.usage || [];
            state.step = "usage";
        });
    }

    function findDeletePlan() {
        return call("deletePlan", { formId: state.formId, fieldId: state.oldId, scanOther: scanOtherValue() }).then(function (json) {
            state.deletePlan = json.plan;
            state.deleteAck = false;
            state.step = "delete";
        });
    }

    function deleteField() {
        var plan = state.deletePlan;
        return call("delete", {
            formId: state.formId,
            fieldId: plan.fieldId,
            fingerprint: plan.fingerprint,
            acknowledge: state.deleteAck ? "true" : "false",
            scanOther: scanOtherValue()
        }).then(function (json) {
            state.result = { id: json.id, deleted: true, changed: json.changed, rowsCopied: 0, fieldId: plan.fieldId, uses: json.uses };
            state.step = "apply";
        });
    }

    function applyPlan() {
        var keys = L.selectedKeys(state.plan.edits || [], state.selection);
        return call("apply", {
            formId: state.formId,
            oldId: state.oldId,
            newId: state.newId,
            fingerprint: state.plan.fingerprint,
            dataMode: state.dataMode,
            selected: JSON.stringify(keys),
            scanOther: scanOtherValue()
        }).then(function (json) {
            state.result = json;
            state.step = "apply";
            // What is left, after the rename: the same check, with nothing filtered out
            return loadResidue().then(function (hits) {
                state.afterResidue = hits;
            });
        });
    }

    function undo(id, force) {
        return call("undo", { id: id, force: force ? "true" : "false" }).then(function (json) {
            setMessage(json.message || "Undone.", "success");
            return json;
        }, function (error) {
            if (error.data && error.data.needsForce) {
                if (window.confirm(error.data.message + "\n\nReplace those changes and undo?")) {
                    return undo(id, true);
                }
                setMessage("Undo cancelled. Nothing was changed.", "secondary");
                return null;
            }
            throw error;
        });
    }

    function loadHistory() {
        return call("history", {}).then(function (json) {
            state.history = json.history || [];
        });
    }

    /* ---------- the dialog ---------- */

    /**
     * Opens the dialog. When the builder has a field selected, the dialog starts on that field, so the user doesn't
     * pick it again. preselect is an ID given by the properties panel's own "Rename safely…" button.
     */
    function open(preselect) {
        if (overlay) {
            return;
        }
        var selected = L.selectedFieldId(builderSelection());
        state.formId = "";
        state.oldId = preselect || selected || "";
        state.fromBuilder = !!(preselect || selected);
        state.step = "rename";
        state.plan = null;
        state.result = null;
        overlay = el("div", { class: "sr-overlay", role: "dialog", "aria-modal": "true", "aria-label": "Safe Rename" });
        overlay.addEventListener("click", function (e) {
            if (e.target === overlay) {
                close();
            }
        });
        document.body.appendChild(overlay);
        document.addEventListener("keydown", onKey);
        run(loadForms);
    }

    function close() {
        if (overlay) {
            overlay.parentNode.removeChild(overlay);
            overlay = null;
            document.removeEventListener("keydown", onKey);
        }
    }

    function onKey(event) {
        if (event.key === "Escape") {
            close();
        }
    }

    function header() {
        return el("div", { class: "modal-header py-2" }, [
            el("h5", { class: "modal-title fs-6 fw-semibold", text: "Safe Rename" }),
            el("div", { class: "ms-auto d-flex gap-2" }, [
                button("History", function () { state.step = "history"; run(loadHistory); }, "outline-secondary", false, "btn-sm"),
                el("button", { type: "button", class: "btn-close", "aria-label": "Close", onclick: close })
            ])
        ]);
    }

    function steps() {
        var order = [["rename", "1 Rename"], ["impact", "2 Impact"], ["data", "3 Data"], ["apply", "4 Apply"]];
        var current = order.map(function (s) { return s[0]; }).indexOf(state.step);
        return el("ul", { class: "nav nav-pills small px-3 pt-2 gap-1" }, order.map(function (s, i) {
            var active = s[0] === state.step;
            var done = i < current;
            return el("li", { class: "nav-item" }, [
                el("span", { class: "nav-link py-1 px-2 " + (active ? "active" : (done ? "text-success" : "disabled")), text: s[1] })
            ]);
        }));
    }

    function message() {
        if (!state.message) {
            return null;
        }
        return alertBox(state.messageKind || "info", state.message);
    }

    function footer(left, right) {
        return el("div", { class: "modal-footer py-2 d-flex justify-content-between gap-2" }, [
            el("div", { class: "d-flex gap-2" }, left || []),
            el("div", { class: "d-flex gap-2" }, right || [])
        ]);
    }

    function body(children) {
        return el("div", { class: "modal-body" }, children.filter(Boolean));
    }

    /* Step 1: pick the form, the field and the new ID */
    function renderRename() {
        var formSelect = el("select", {
            class: "form-select", id: "sr-form", onchange: function (e) {
                state.formId = e.target.value;
                state.oldId = "";
                state.fromBuilder = false;
                run(loadFields);
            }
        }, state.forms.map(function (f) {
            return el("option", { value: f.id, selected: f.id === state.formId, text: f.name + " (" + (f.table || "no table") + ")" });
        }));
        var fieldSelect = el("select", {
            class: "form-select", id: "sr-field", onchange: function (e) {
                state.oldId = e.target.value;
                state.fromBuilder = false;
                state.newId = "";
                render();
            }
        }, state.fields.map(function (f) {
            var count = L.usageLabel(state.counts[f.id]);
            return el("option", { value: f.id, selected: f.id === state.oldId, text: f.label + " (" + f.id + ")" + (count ? " · " + count : "") });
        }));
        var current = state.fields.filter(function (f) { return f.id === state.oldId; })[0];
        var input = el("input", {
            class: "form-control", id: "sr-newid", type: "text", value: state.newId, autocomplete: "off", spellcheck: "false",
            oninput: function (e) {
                state.newId = e.target.value.trim();
                updateHint();
            }
        });
        var hint = el("div", { class: "form-text", id: "sr-hint" });
        var suggest = button("Suggest from label", function () {
            if (current) {
                state.newId = L.suggestId(current.label);
                input.value = state.newId;
                updateHint();
            }
        }, "outline-secondary", !current);
        var scanCheck = el("input", {
            class: "form-check-input", type: "checkbox", id: "sr-scan-other", checked: state.scanOther,
            onchange: function (e) { state.scanOther = e.target.checked; }
        });
        var nextButton = button("Find where it's used", function () { run(findPlan); }, "primary", true);
        function updateHint() {
            var problem = state.newId ? L.idProblem(state.oldId, state.newId) : "";
            hint.textContent = problem || (state.newId ? "Looks good. Joget checks the rest when you continue." : "");
            hint.className = "form-text " + (problem ? "text-danger" : "text-success");
            nextButton.disabled = !state.newId || !!problem || state.busy || !state.oldId;
        }
        setTimeout(updateHint, 0);
        return [
            body([
                state.fromBuilder && current ? alertBox("info", "Selected in the builder: " + current.label + " (" + current.id + ").") : null,
                !state.fromBuilder ? alertBox("secondary", "No field is selected in the builder. Choose one below, or select a field and use Rename safely… in its properties.") : null,
                el("p", { class: "small text-body-secondary mb-3", text: "Choose the field and its new ID. Next you see every place that uses the ID, before anything changes." }),
                alertBox("warning", "Save the form in the builder first. Renames work from the saved form, and unsaved changes would be lost."),
                el("div", { class: "mb-3" }, [el("label", { class: "form-label", for: "sr-form", text: "Form" }), formSelect]),
                el("div", { class: "mb-3" }, [el("label", { class: "form-label", for: "sr-field", text: "Field" }), fieldSelect]),
                el("div", { class: "mb-1" }, [
                    el("label", { class: "form-label", for: "sr-newid", text: "New ID" }),
                    el("div", { class: "input-group" }, [input, suggest])
                ]),
                hint,
                el("div", { class: "form-check mt-3" }, [
                    scanCheck,
                    el("label", { class: "form-check-label small", for: "sr-scan-other", text: "Also check other apps on this server (slower)" })
                ])
            ]),
            footer([
                button("Where is it used?", function () { run(findUsage); }, "outline-secondary", !state.oldId),
                button("Delete field", function () { run(findDeletePlan); }, "outline-danger", !state.oldId)
            ], [
                button("Close", close, "outline-secondary"),
                nextButton
            ])
        ];
    }

    /* Impact: the list of places, grouped by kind */
    function editRow(edit) {
        var applied = L.isApplied(edit);
        var locked = L.isLocked(edit);
        var control = applied ? el("input", {
            class: "form-check-input mt-1 flex-shrink-0", type: "checkbox", checked: !!(locked || state.selection[edit.key]), disabled: locked,
            onchange: function (e) { state.selection[edit.key] = e.target.checked; render(); }
        }) : el("span", { class: "flex-shrink-0 px-1 text-body-secondary", text: "–" });
        return el("div", { class: "list-group-item d-flex gap-2 align-items-start" }, [
            control,
            el("div", { class: "flex-grow-1 min-width-0" }, [
                el("div", { class: "fw-semibold small", text: edit.location }),
                el("div", { class: "font-monospace small text-body-secondary text-break", text: edit.snippet || (edit.before + " → " + edit.after) })
            ]),
            tierBadge(edit.tier)
        ]);
    }

    function listGroup(title, edits) {
        if (!edits.length) {
            return null;
        }
        return el("div", { class: "list-group mb-3" }, [
            el("div", { class: "list-group-item list-group-item-secondary fw-semibold small", text: title + " · " + edits.length })
        ].concat(edits.map(editRow)));
    }

    function renderImpact() {
        var plan = state.plan;
        var summary = L.summarize(plan, state.selection);
        var scope = plan.scope || {};
        var groups = L.groupEdits(plan.edits || []);
        var chips = el("div", { class: "d-flex flex-wrap gap-2 mb-3 align-items-center" }, [
            el("span", { class: "fw-semibold", text: plan.oldId + " → " + plan.newId }),
            el("span", { class: "badge bg-success", text: summary.exact + " exact" }),
            el("span", { class: "badge bg-warning text-dark", text: summary.review + " to review" }),
            el("span", { class: "badge bg-secondary", text: summary.alreadySafe + " already safe" }),
            summary.manual ? el("span", { class: "badge bg-info text-dark", text: summary.manual + " change by hand" }) : null,
            summary.outside ? el("span", { class: "badge bg-dark", text: summary.outside + " in other apps" }) : null,
            el("span", { class: "badge bg-primary", text: summary.ticked + " ticked" })
        ]);
        var scopeLine = alertBox("info", "Changes only the " + (scope.formsOnTable || []).length + " form(s) that store to "
            + (scope.table || "this table") + (scope.formsOnTable && scope.formsOnTable.length ? " (" + scope.formsOnTable.join(", ") + ")" : "")
            + ", and the lists, userviews, scripts and SQL that use them. " + (scope.formsElsewhere || 0)
            + " form(s) on other tables are not changed.");
        var lists = L.KIND_ORDER.map(function (kind) {
            return listGroup(L.kindLabel(kind), L.allInGroup(groups[kind]));
        });
        var outside = state.residue.length ? el("div", { class: "mb-3" }, [
            alertBox("warning", "These mention " + plan.oldId + " but this rename does not change them. Check each one by hand before you apply: it may break after the rename."),
            el("div", { class: "list-group" }, [
                el("div", { class: "list-group-item list-group-item-warning fw-semibold small", text: "Outside the plan · " + state.residue.length })
            ].concat(state.residue.map(function (hit) {
                return el("div", { class: "list-group-item" }, [
                    el("div", { class: "fw-semibold small", text: hit.location }),
                    el("div", { class: "font-monospace small text-body-secondary text-break", text: hit.snippet })
                ]);
            })))
        ]) : null;
        var notChecked = el("div", { class: "small text-body-secondary" }, [
            el("div", { class: "fw-semibold", text: "Not checked yet" }),
            el("ul", { class: "mb-0" }, (plan.notScanned || []).map(function (n) { return el("li", { text: n }); }))
        ]);
        var warnings = (plan.blocks || []).map(function (b) { return alertBox("danger", b); })
            .concat((plan.warnings || []).map(function (w) { return alertBox("warning", w); }));
        return [
            body([scopeLine].concat(warnings, [chips], lists, [outside, notChecked])),
            footer([button("Back", function () { state.step = "rename"; render(); }, "outline-secondary")], [
                button("Tick all text matches", function () {
                    (plan.edits || []).forEach(function (edit) {
                        if (edit.tier === "review") {
                            state.selection[edit.key] = true;
                        }
                    });
                    render();
                }, "outline-secondary"),
                button("Next: the data", function () { state.step = "data"; render(); }, "primary", !L.canContinue(plan))
            ])
        ];
    }

    /* Step 3: the data */
    function dataOption(value, title, note, disabled) {
        return el("label", { class: "list-group-item d-flex gap-2 align-items-start" + (disabled ? " text-body-secondary" : ""), for: "sr-data-" + value }, [
            el("input", {
                class: "form-check-input mt-1", type: "radio", name: "sr-data", id: "sr-data-" + value,
                checked: state.dataMode === value, disabled: disabled,
                onchange: function () { state.dataMode = value; render(); }
            }),
            el("div", {}, [el("div", { class: "fw-semibold small", text: title }), el("div", { class: "small text-body-secondary", text: note })])
        ]);
    }

    function renderData() {
        var choice = L.dataChoice(state.dataCheck);
        var summaryLine = state.dataCheck
            ? el("p", { class: "small text-body-secondary mb-3", text: "Table " + state.dataCheck.table + ": " + state.dataCheck.withOldValue + " records have a value in " + state.dataCheck.oldColumn + "." })
            : null;
        return [
            body([
                summaryLine,
                state.dataError ? alertBox("warning", state.dataError) : null,
                alertBox(choice.canCopy ? "info" : "danger", choice.message),
                el("div", { class: "list-group" }, [
                    dataOption("copy", "Copy the values, keep the old column", "Safest. Undo needs nothing back.", !choice.canCopy),
                    dataOption("none", "Don't move the data", "For a form with only test records.", false)
                ])
            ]),
            footer([button("Back", function () { state.step = "impact"; render(); }, "outline-secondary")], [
                button("Review and apply", function () { state.step = "apply"; render(); }, "primary", state.busy)
            ])
        ];
    }

    /* Step 4: apply, then the result */
    function renderApply() {
        if (state.result) {
            return renderResult();
        }
        var keys = L.selectedKeys(state.plan.edits || [], state.selection);
        var owners = {};
        var kinds = {};
        (state.plan.edits || []).forEach(function (edit) {
            var owner = edit.ownerKind + ":" + edit.ownerId;
            if (keys.indexOf(edit.key) !== -1 && !owners[owner]) {
                owners[owner] = true;
                kinds[edit.ownerKind] = (kinds[edit.ownerKind] || 0) + 1;
            }
        });
        return [
            body([
                el("p", { class: "small mb-3", text: "This changes " + keys.length + " references in " + L.definitionsPhrase(kinds) + (state.dataMode === "copy" ? ", and copies the values." : ".") }),
                alertBox("warning", "After applying, reload this builder page before editing the form. The open builder still has the old ID, and saving it would put it back.")
            ]),
            footer([button("Back", function () { state.step = "data"; render(); }, "outline-secondary")], [
                button(state.busy ? "Applying…" : "Apply rename", function () {
                    if (window.confirm("Rename " + state.oldId + " to " + state.newId + " in " + formName(state.formId) + "?")) {
                        run(applyPlan);
                    }
                }, "primary", state.busy)
            ])
        ];
    }

    /** After an apply: whether the old ID is still mentioned anywhere the check looks. */
    function afterResidueBox() {
        var hits = state.afterResidue;
        if (hits === null || result().deleted) {
            return null;
        }
        if (!hits.length) {
            return alertBox("success", "No mentions of " + state.oldId + " are left in the places the check looks.");
        }
        return el("div", { class: "mb-3" }, [
            alertBox("danger", hits.length + " mention(s) of " + state.oldId + " are left. Check each one before you use the form or list."),
            el("div", { class: "list-group" }, hits.map(function (hit) {
                return el("div", { class: "list-group-item" }, [
                    el("div", { class: "fw-semibold small", text: hit.location }),
                    el("div", { class: "font-monospace small text-body-secondary text-break", text: hit.snippet })
                ]);
            }))
        ]);
    }

    function result() {
        return state.result || {};
    }

    function renderResult() {
        var result = state.result;
        var reportBox = el("pre", { class: "small bg-body-secondary p-2 rounded mb-0 mt-3", id: "sr-report", hidden: true });
        var headline = result.deleted
            ? "Deleted " + result.fieldId + ". Its data column was kept." + (result.uses ? " " + (result.uses === 1 ? "1 use was" : result.uses + " uses were") + " left to fix by hand." : "")
            : "Renamed " + state.oldId + " to " + state.newId + ": " + result.changed + " definitions changed, " + result.rowsCopied + " values copied.";
        return [
            body([
                alertBox("success", headline),
                afterResidueBox(),
                el("div", { class: "d-flex flex-wrap gap-2" }, [
                    button("Show report", function () {
                        call("report", { id: result.id }).then(function (json) {
                            reportBox.textContent = json.report;
                            reportBox.hidden = false;
                        }).catch(function (error) { setMessage(error.message, "danger"); render(); });
                    }, "outline-secondary"),
                    button(result.deleted ? "Undo this delete" : "Undo this rename", function () {
                        if (window.confirm(result.deleted ? "Put " + result.fieldId + " back in the form?" : "Undo the rename of " + state.oldId + "?")) {
                            run(function () { return undo(result.id, false).then(function () { state.result = null; state.step = "rename"; }); });
                        }
                    }, "outline-danger"),
                    button("History", function () { state.step = "history"; run(loadHistory); }, "outline-secondary")
                ]),
                reportBox,
                el("p", { class: "small text-body-secondary mt-3 mb-0", text: "Open the lists and forms named in the impact step to test them. Reload this builder before editing the form." })
            ]),
            footer([], [button("Close", close, "primary")])
        ];
    }

    /* Where a field is used: read only */
    function renderUsage() {
        var list = state.usage || [];
        var groups = L.KIND_ORDER.map(function (kind) {
            var items = list.filter(function (e) { return (e.ownerKind || "form") === kind; });
            if (!items.length) {
                return null;
            }
            return el("div", { class: "list-group mb-3" }, [
                el("div", { class: "list-group-item list-group-item-secondary fw-semibold small", text: L.kindLabel(kind) + " · " + items.length })
            ].concat(items.map(function (item) {
                return el("div", { class: "list-group-item d-flex gap-2 align-items-start" }, [
                    el("div", { class: "flex-grow-1 min-width-0" }, [
                        el("div", { class: "fw-semibold small", text: item.location }),
                        el("div", { class: "font-monospace small text-body-secondary text-break", text: item.text })
                    ]),
                    tierBadge(item.tier)
                ]);
            })));
        }).filter(Boolean);
        return [
            body([
                el("p", { class: "small mb-3", text: "Where " + state.oldId + " is used: " + list.length + " places. Read only, nothing is changed." }),
                groups.length ? null : el("p", { class: "small text-body-secondary", text: "Nothing in this app refers to this field in the places Safe Rename checks." })
            ].concat(groups)),
            footer([button("Back to Rename", function () { state.step = "rename"; render(); }, "outline-secondary")], [])
        ];
    }

    /* Safe delete: the uses, then the confirmation */
    function renderDelete() {
        var plan = state.deletePlan;
        var uses = plan.uses || [];
        var needs = L.needsAcknowledgement(plan.usesCount);
        var ack = el("input", {
            class: "form-check-input", type: "checkbox", id: "sr-ack", checked: state.deleteAck,
            onchange: function (e) { state.deleteAck = e.target.checked; render(); }
        });
        var list = uses.length ? el("div", { class: "list-group mb-3" }, [
            el("div", { class: "list-group-item list-group-item-secondary fw-semibold small", text: "Uses of " + plan.fieldId + " · " + uses.length })
        ].concat(uses.map(function (item) {
            return el("div", { class: "list-group-item d-flex gap-2 align-items-start" }, [
                el("div", { class: "flex-grow-1 min-width-0" }, [
                    el("div", { class: "fw-semibold small", text: item.location }),
                    el("div", { class: "font-monospace small text-body-secondary text-break", text: item.text })
                ]),
                tierBadge(item.tier)
            ]);
        }))) : null;
        return [
            body([
                el("p", { class: "fw-semibold mb-2", text: "Delete " + plan.fieldId + " from " + plan.formName + "?" }),
                alertBox(needs ? "warning" : "info", L.deleteWarning(plan.usesCount)),
                list,
                needs ? el("div", { class: "form-check" }, [
                    ack,
                    el("label", { class: "form-check-label small", for: "sr-ack", text: "I've read the list. Delete it anyway." })
                ]) : null
            ]),
            footer([button("Back", function () { state.step = "rename"; render(); }, "outline-secondary")], [
                button("Delete field", function () {
                    if (window.confirm("Delete " + plan.fieldId + " from " + plan.formName + "? Undo can put it back.")) {
                        run(deleteField);
                    }
                }, "danger", state.busy || (needs && !state.deleteAck))
            ])
        ];
    }

    /* History: the last renames, each with Undo */
    function renderHistory() {
        if (state.history === null) {
            // not loaded yet: say so, rather than claiming there are no renames
            return [
                body([el("p", { class: "small text-body-secondary mb-0", text: state.busy ? "Loading…" : "" })]),
                footer([button("Back to Rename", function () { state.step = "rename"; run(loadForms); }, "outline-secondary")], [])
            ];
        }
        var list = state.history;
        var rows = list.length ? list.map(function (item) {
            var undoable = item.state === "applied";
            return el("div", { class: "list-group-item d-flex gap-2 align-items-center" }, [
                el("div", { class: "flex-grow-1 min-width-0" }, [
                    el("div", { class: "fw-semibold small", text: item.oldId + " → " + item.newId + "  ·  " + new Date(item.time).toLocaleString() }),
                    el("div", { class: "small text-body-secondary", text: "by " + item.user + ", " + item.changes + " definitions, " + item.rowsCopied + " values copied" })
                ]),
                el("span", { class: "badge " + (undoable ? "bg-success" : "bg-secondary"), text: item.state }),
                button("Undo", function () {
                    if (window.confirm("Undo the rename of " + item.oldId + " to " + item.newId + "?")) {
                        run(function () { return undo(item.id, false).then(loadHistory); });
                    }
                }, "outline-danger", !undoable || state.busy, "btn-sm")
            ]);
        }) : [el("p", { class: "small text-body-secondary mb-0", text: "No renames yet in this app version." })];
        return [
            body([el("div", { class: "list-group" }, rows)]),
            footer([button("Back to Rename", function () { state.step = "rename"; run(loadForms); }, "outline-secondary")], [])
        ];
    }

    function render() {
        if (!overlay) {
            return;
        }
        var parts;
        if (state.step === "rename") {
            parts = renderRename();
        } else if (state.step === "impact" && state.plan) {
            parts = renderImpact();
        } else if (state.step === "data" && state.plan) {
            parts = renderData();
        } else if (state.step === "apply" && (state.plan || state.result)) {
            parts = renderApply();
        } else if (state.step === "usage" && state.usage) {
            parts = renderUsage();
        } else if (state.step === "delete" && state.deletePlan) {
            parts = renderDelete();
        } else if (state.step === "history") {
            parts = renderHistory();
        } else {
            parts = [body([el("p", { class: "small text-body-secondary mb-0", text: state.busy ? "Loading…" : "" })]), footer([], [])];
        }
        var dialog = el("div", { class: "modal-content sr-dialog" }, [
            header(),
            steps(),
            message(),
            parts[0],
            parts[1]
        ]);
        overlay.textContent = "";
        overlay.appendChild(dialog);
    }

    /* ---------- the entry point in the properties panel ---------- */

    /**
     * Puts "Rename safely…" under the ID input of the selected field, in the builder's properties panel. The input is
     * the one whose value is the selected field's ID, outside the canvas and this dialog. If the properties panel is
     * not showing that field, nothing is added.
     */
    var pending = false;
    function addRenameButtons() {
        pending = false;
        var selected = L.selectedFieldId(builderSelection());
        if (!selected) {
            return;
        }
        var inputs = document.querySelectorAll("input");
        for (var i = 0; i < inputs.length; i++) {
            var input = inputs[i];
            if (input.value !== selected || input.closest("#builder_canvas") || input.closest(".sr-dialog")) {
                continue;
            }
            var row = input.parentElement;
            if (!row || (row.nextElementSibling && row.nextElementSibling.classList.contains("sr-id-row"))) {
                continue;
            }
            var holder = el("div", { class: "sr-id-row text-end mt-1" }, [
                el("button", {
                    type: "button", class: "btn btn-link btn-sm p-0 sr-id-button", text: "Rename safely…",
                    onclick: function (e) { e.preventDefault(); open(selected); }
                })
            ]);
            row.insertAdjacentElement("afterend", holder);
        }
    }

    function scheduleButtons() {
        if (!pending) {
            pending = true;
            setTimeout(addRenameButtons, 150);
        }
    }

    function start() {
        scheduleButtons();
        if (window.MutationObserver) {
            new MutationObserver(scheduleButtons).observe(document.body, { childList: true, subtree: true });
        }
    }

    if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", start);
    } else {
        start();
    }
})();
