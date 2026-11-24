/*
 * Safe Rename: the checks and groupings the panel uses, as plain functions over plain data.
 * The server makes the plan; this file only reads it, so the panel and the tests agree on what a plan means.
 * Loaded in the browser as window.SafeRenameLogic, and by Node as a module (npm test).
 */
(function (root, factory) {
    if (typeof module === "object" && module.exports) {
        module.exports = factory();
    } else {
        root.SafeRenameLogic = factory();
    }
})(typeof self !== "undefined" ? self : this, function () {
    "use strict";

    var MAX_ID_LENGTH = 62;
    var RESERVED = ["id", "dateCreated", "dateModified", "createdBy", "createdByName", "modifiedBy", "modifiedByName"];
    var ID_FORMAT = /^[A-Za-z][A-Za-z0-9_]*$/;

    var TIER_LABEL = {
        "exact": "Exact",
        "review": "Review",
        "already-safe": "Already safe",
        "manual": "Change by hand",
        "outside": "Other app"
    };

    var KIND_ORDER = ["form", "datalist", "userview", "process", "app"];
    var KIND_LABEL = {
        "form": "Forms",
        "datalist": "Lists",
        "userview": "Userviews",
        "process": "Processes (change by hand)",
        "app": "Other apps (report only)"
    };
    var TIERS = ["exact", "review", "already-safe", "manual", "outside"];

    /** A suggested ID from a field's label: "Leave type" becomes "leave_type". */
    function suggestId(label) {
        var id = String(label || "")
            .toLowerCase()
            .replace(/[^a-z0-9]+/g, "_")
            .replace(/^_+|_+$/g, "");
        if (id === "") {
            return "field";
        }
        if (!/^[a-z]/.test(id)) {
            id = "f_" + id;
        }
        return id.length > MAX_ID_LENGTH ? id.slice(0, MAX_ID_LENGTH).replace(/_+$/, "") : id;
    }

    /** The reason a new ID can't be used, or "" when it can. Mirrors the server's rules, which decide. */
    function idProblem(oldId, newId) {
        if (!newId) {
            return "Type a new ID.";
        }
        if (!ID_FORMAT.test(newId)) {
            return "Use letters, digits and underscores, starting with a letter.";
        }
        if (newId.length > MAX_ID_LENGTH) {
            return "Use " + MAX_ID_LENGTH + " characters or fewer, so its column name fits the database.";
        }
        if (RESERVED.indexOf(newId) !== -1) {
            return "\"" + newId + "\" is a name Joget uses for every form. Choose another.";
        }
        if (newId === oldId) {
            return "The new ID is the same as the current one.";
        }
        return "";
    }

    /** True for the edits the rename changes: exact references, and text matches the user ticks. */
    function isApplied(edit) {
        return edit.tier === "exact" || edit.tier === "review";
    }

    /** The field's own ID is always changed, so its edit can't be unticked. */
    function isLocked(edit) {
        return /\/properties\/id$/.test(edit.pointer) && edit.tier === "exact";
    }

    /** Ticked by default: every exact reference. Text matches are for review, so they start unticked. */
    function defaultSelection(edits) {
        var selection = {};
        edits.forEach(function (edit) {
            selection[edit.key] = edit.tier === "exact";
        });
        return selection;
    }

    /** Keys of the edits that will be applied: ticked ones, and every locked edit. */
    function selectedKeys(edits, selection) {
        return edits
            .filter(function (edit) {
                return isApplied(edit) && (isLocked(edit) || selection[edit.key] === true);
            })
            .map(function (edit) {
                return edit.key;
            });
    }

    /**
     * Edits grouped by where they live (forms, lists, userviews, processes, other apps), then by tier. Each group
     * holds a list per tier, in the order the server gave.
     */
    function groupEdits(edits) {
        var groups = {};
        KIND_ORDER.forEach(function (kind) {
            groups[kind] = {};
            TIERS.forEach(function (tier) {
                groups[kind][tier] = [];
            });
        });
        edits.forEach(function (edit) {
            var kind = groups[edit.ownerKind] ? edit.ownerKind : "form";
            var tier = groups[kind][edit.tier] ? edit.tier : "already-safe";
            groups[kind][tier].push(edit);
        });
        return groups;
    }

    /** The group's edits in tier order, for listing. */
    function allInGroup(group) {
        return TIERS.reduce(function (list, tier) {
            return list.concat(group[tier]);
        }, []);
    }

    /** The heading for a kind of place. */
    function kindLabel(kind) {
        return KIND_LABEL[kind] || kind;
    }

    /** Counts for the summary line of the impact step. */
    function summarize(plan, selection) {
        var edits = plan.edits || [];
        var ticked = selectedKeys(edits, selection || {}).length;
        return {
            exact: plan.exactCount || 0,
            review: plan.reviewCount || 0,
            alreadySafe: plan.alreadySafeCount || 0,
            manual: plan.manualCount || 0,
            outside: plan.outsideCount || 0,
            ticked: ticked,
            blocks: (plan.blocks || []).length,
            warnings: (plan.warnings || []).length
        };
    }

    /** Whether the Next step may run: no blocking problem, and the plan came back. */
    function canContinue(plan) {
        return !!plan && plan.canApply === true;
    }

    /**
     * What the data step offers, from the server's data check. Copying is refused when the new column already
     * holds values, so nothing is overwritten unseen.
     */
    function dataChoice(dataCheck) {
        if (!dataCheck) {
            return { canCopy: false, message: "The data could not be checked, so it won't be copied." };
        }
        if (dataCheck.newColumnExists && dataCheck.alreadyInNewColumn > 0) {
            return {
                canCopy: false,
                message: dataCheck.newColumn + " already holds " + dataCheck.alreadyInNewColumn
                    + " values. Choose another ID, or clear that column first."
            };
        }
        if (dataCheck.withOldValue === 0) {
            return { canCopy: true, message: "No records have a value in " + dataCheck.oldColumn + ", so there is nothing to copy." };
        }
        return {
            canCopy: true,
            message: dataCheck.withOldValue + " records have a value. They are copied to " + dataCheck.newColumn
                + " and " + dataCheck.oldColumn + " is kept."
        };
    }

    /** The badge text for a field's use count: "Not used", "1 use", "11 uses". Unknown counts show nothing. */
    function usageLabel(count) {
        if (typeof count !== "number") {
            return "";
        }
        if (count === 0) {
            return "Not used";
        }
        return count === 1 ? "1 use" : count + " uses";
    }

    /** A field still used elsewhere can be deleted only after the user has seen the list and confirmed. */
    function needsAcknowledgement(usesCount) {
        return usesCount > 0;
    }

    /** The warning above the delete button, from the number of uses. */
    function deleteWarning(usesCount) {
        if (usesCount === 0) {
            return "Nothing else uses this field. Its data column stays in the database, so Undo can put it back.";
        }
        return "This field is used in " + usesCount + (usesCount === 1 ? " place" : " places")
            + ". Those places will break unless you change them. Tick the box to confirm.";
    }

    /**
     * The field ID of the element selected in the builder, or "" when the selection is not a field (a form, section,
     * column or layout container). selection is {className, id} as the builder reports it.
     */
    function selectedFieldId(selection) {
        if (!selection || !selection.id) {
            return "";
        }
        if (/(^|\.)(Form|Section|Column|Columns|Container)$/.test(selection.className || "")) {
            return "";
        }
        return selection.id;
    }

    /** The label the panel shows for a tier. */
    function tierLabel(tier) {
        return TIER_LABEL[tier] || tier;
    }

    /** Every top-level JSON object in a text, in order. Text outside the objects is ignored. */
    function jsonObjects(text) {
        var found = [];
        var depth = 0;
        var start = -1;
        var inString = false;
        var escaped = false;
        for (var i = 0; i < text.length; i++) {
            var c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c === "\\") {
                    escaped = true;
                } else if (c === "\"") {
                    inString = false;
                }
            } else if (c === "\"") {
                inString = depth > 0;
            } else if (c === "{") {
                if (depth === 0) {
                    start = i;
                }
                depth++;
            } else if (c === "}" && depth > 0) {
                depth--;
                if (depth === 0) {
                    try {
                        found.push(JSON.parse(text.slice(start, i + 1)));
                    } catch (e) {
                        // not JSON: skip it
                    }
                }
            }
        }
        return found;
    }

    /**
     * The service's answer from a reply body. Joget puts its own {"error": ...} in front of the body of a non-200 reply,
     * so when the body isn't one JSON value, the last object that has an "ok" is the plugin's answer.
     */
    function parseReply(text, status) {
        var body = String(text || "");
        try {
            var whole = JSON.parse(body);
            if (whole && typeof whole === "object") {
                return whole;
            }
        } catch (e) {
            // more than one JSON value, or none
        }
        var objects = jsonObjects(body);
        for (var i = objects.length - 1; i >= 0; i--) {
            if (objects[i] && Object.prototype.hasOwnProperty.call(objects[i], "ok")) {
                return objects[i];
            }
        }
        return { ok: false, message: "The server sent an unexpected answer (" + status + ")." };
    }

    var DEFINITION_NOUN = { "form": ["form", "forms"], "datalist": ["list", "lists"], "userview": ["userview", "userviews"] };

    /**
     * What an apply changes, in words: "2 forms, 1 list and 1 userview". Takes the number of changed definitions
     * per kind, such as { form: 2, datalist: 1 }. Kinds that are never written (process, app) are left out.
     */
    function definitionsPhrase(counts) {
        var parts = [];
        ["form", "datalist", "userview"].forEach(function (kind) {
            var n = (counts && counts[kind]) || 0;
            if (n > 0) {
                parts.push(n + " " + DEFINITION_NOUN[kind][n === 1 ? 0 : 1]);
            }
        });
        if (!parts.length) {
            return "definitions";
        }
        if (parts.length === 1) {
            return parts[0];
        }
        return parts.slice(0, -1).join(", ") + " and " + parts[parts.length - 1];
    }

    return {
        definitionsPhrase: definitionsPhrase,
        parseReply: parseReply,
        suggestId: suggestId,
        idProblem: idProblem,
        isLocked: isLocked,
        defaultSelection: defaultSelection,
        selectedKeys: selectedKeys,
        isApplied: isApplied,
        allInGroup: allInGroup,
        kindLabel: kindLabel,
        KIND_ORDER: KIND_ORDER,
        groupEdits: groupEdits,
        summarize: summarize,
        canContinue: canContinue,
        dataChoice: dataChoice,
        tierLabel: tierLabel,
        selectedFieldId: selectedFieldId,
        usageLabel: usageLabel,
        needsAcknowledgement: needsAcknowledgement,
        deleteWarning: deleteWarning,
        MAX_ID_LENGTH: MAX_ID_LENGTH
    };
});
