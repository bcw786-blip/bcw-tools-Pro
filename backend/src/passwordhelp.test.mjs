import assert from "node:assert";
import { normalizeTemp } from "./passwordhelp.js";
import { effectivePermissions, sanitizePermissions } from "./admin.js";

// Temporary password typing: case, hyphen and spaces forgiven.
assert.equal(normalizeTemp("abcd-efgh"), "ABCDEFGH");
assert.equal(normalizeTemp(" abcd efgh "), "ABCDEFGH");
assert.equal(normalizeTemp(""), "");
// Right defaults off for team admins, owner always has it.
assert.equal(effectivePermissions({ role: "admin", permissions: null }).passwordHelp, false);
assert.equal(effectivePermissions({ role: "owner" }).passwordHelp, true);
assert.equal(effectivePermissions({ role: "admin", permissions: JSON.stringify({ passwordHelp: true }) }).passwordHelp, true);
// A non-owner manager cannot grant it.
const actor = { role: "admin", permissions: JSON.stringify({ manageAdmins: true, passwordHelp: true }) };
assert.equal(sanitizePermissions({ passwordHelp: true }, actor, null).passwordHelp, false);
console.log("passwordhelp.test.mjs: all checks passed");
