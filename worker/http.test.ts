import assert from "node:assert/strict";
import test from "node:test";
import { spawnSync } from "node:child_process";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { authorized, PREFIX, route } from "./http";
import { parseQueries } from "./queries";

test("deployment guard parses JSONC and rejects unprovisioned D1 databases", () => {
  const directory = mkdtempSync(join(tmpdir(), "inventory-deployment-test-"));
  const script = fileURLToPath(
    new URL("../tools/check-deployment.mjs", import.meta.url),
  );
  try {
    for (const [id, expectedStatus] of [
      ["12345678-1234-1234-1234-123456789abc", 0],
      ["00000000-0000-0000-0000-000000000000", 1],
    ] as const) {
      writeFileSync(
        join(directory, "wrangler.jsonc"),
        `{// D1 configuration\n"d1_databases":[{"database_id":"${id}",}],}`,
      );
      const result = spawnSync(process.execPath, [script], {
        cwd: directory,
        encoding: "utf8",
      });
      assert.equal(result.status, expectedStatus, result.stderr);
      if (expectedStatus === 1) {
        assert.match(result.stderr, /Create a Cloudflare D1 database/);
      }
    }
  } finally {
    rmSync(directory, { recursive: true });
  }
});

test("routes only the requested subpath without affecting the existing site", () => {
  assert.equal(route(PREFIX), "redirect");
  for (const suffix of ["/", "/health", "/openapi.json"]) {
    assert.equal(route(PREFIX + suffix), "public");
  }
  assert.equal(route(`${PREFIX}/api/items/1`), "api");
  for (const path of [
    "/",
    "/demo/other",
    `${PREFIX}_other/api/items`,
    `${PREFIX}/query`,
  ]) {
    assert.equal(route(path), "missing");
  }
});

test("accepts either API token header and fails closed without a secret", async () => {
  const token = "local-test-token-with-32-characters";
  assert.equal(await authorized(new Headers({ token }), token), true);
  assert.equal(
    await authorized(new Headers({ Authorization: `Bearer ${token}` }), token),
    true,
  );
  assert.equal(await authorized(new Headers({ token: "wrong" }), token), false);
  assert.equal(await authorized(new Headers(), token), false);
  assert.equal(await authorized(new Headers({ token }), undefined), false);
});

test("database gateway accepts parameterized queries, not malformed SQL envelopes", () => {
  assert.deepEqual(
    parseQueries({ batch: [{ sql: "SELECT ?", params: [1, null, "gown"] }] }),
    [{ sql: "SELECT ?", params: [1, null, "gown"] }],
  );
  for (const input of [
    null,
    {},
    { batch: [] },
    { batch: [{ sql: 123, params: [] }] },
    { batch: [{ sql: "SELECT ?", params: [true] }] },
  ]) {
    assert.throws(() => parseQueries(input));
  }
});
