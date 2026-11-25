import { readFileSync } from "node:fs";
import { parse } from "jsonc-parser";

const errors = [];
const config = parse(readFileSync("wrangler.jsonc", "utf8"), errors, {
  allowTrailingComma: true,
});
if (errors.length) throw new Error("Invalid wrangler.jsonc syntax");
const databaseId = config.d1_databases[0].database_id;
if (
  !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(
    databaseId,
  ) ||
  databaseId === "00000000-0000-0000-0000-000000000000"
) {
  throw new Error(
    "Create a Cloudflare D1 database and set its database_id in wrangler.jsonc before deploying",
  );
}
