# Inventory API

## Build, test, and lint

Run commands from the repository root. Java needs JDK 17+ and Maven; Worker tooling needs Node 22.12+ (`npm ci` to install dependencies).

| Task                                                                    | Command                                                                                              |
| ----------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------- |
| Build the runnable Java JAR, run JUnit tests, and check Java formatting | `mvn verify`                                                                                         |
| Run one Java test method                                                | `mvn -Dtest=ApiIntegrationTest#gownDescriptorsPersistAndCombineWithExistingSearchFilters test`       |
| Check or apply Java formatting                                          | `mvn spotless:check` / `mvn spotless:apply`                                                          |
| Check Worker TypeScript, tests, and formatting                          | `npm run typecheck && npm test && npm run lint`                                                      |
| Run one Worker test by name                                             | `npm exec -- tsx --test --test-name-pattern='routes only the requested subpath' worker/http.test.ts` |
| Regenerate Worker binding types after Wrangler binding changes          | `npm run types`                                                                                      |
| Apply Worker tooling formatting                                         | `npm run format`                                                                                     |
| Build the container image as in CI                                      | `docker build -t inventory-api:test .`                                                               |

For Java-only local development, set `INVENTORY_API_TOKEN` to a local value of at least 24 characters and run `java -jar target/inventory-api-1.0.0.jar` after building. The API defaults to `http://localhost:8080/inventory_api/` and an ignored `inventory.db`; override with `PORT` and `SQLITE_URL`. For the full local Worker/container stack, use Docker, put the local token in ignored `.dev.vars`, run `npx wrangler d1 migrations apply inventory-api --local`, then `npm run dev`. The `npm run db:migrate` script targets remote D1.

## Architecture

- `ApiServer` is the Java HTTP entry point. It handles routing, authentication, and request/response formatting; `Catalog` validates requests against `src/main/resources/contracts.json`; `InventoryService` owns CRUD, reports, filtering, and version checks. `Main` selects SQLite locally or D1 in the container.
- In production, the Worker gates `/inventory_api/` traffic and forwards it to a named Java Cloudflare Container. The Java `D1Database` adapter calls `http://inventory.d1/query`, which the container intercepts and routes to the private `D1Gateway` Worker entry point. The gateway binds parameters and runs D1 batches; the container has no public Internet egress or Cloudflare account credentials. D1, not the container filesystem, holds production data.
- The SQLite and D1 adapters implement the same batched `Database` interface. Java HTTP integration tests use in-memory SQLite, `SqliteDatabaseTest` covers file persistence and migration upgrades, and `D1DatabaseTest` exercises the adapter through a local HTTP gateway backed by SQLite. Worker tests cover routing, auth, gateway request validation, and deployment configuration without calling a live service.

## Repository conventions

- **API changes:** Keep the runtime contract, validation, and generated OpenAPI aligned. For intentional upstream refreshes, run `node tools/generate-contract.mjs /path/to/inventory-swagger.json`; preserve the selected BridalLive names, types, and local extensions in the generator. Run `node tools/generate-openapi.mjs` after changing the contract or documented routes and check in the generated resource. The hosted spec describes implemented routes, not the entire upstream API; there is no runtime dependency on BridalLive.
- **Storage and schema:** Resource tables store payloads in `data` JSON with database-owned `id` and `version`; generated columns expose fields used by foreign keys, indexes, or triggers. Keep SQL compatible with both SQLite and D1. For schema changes, add a numbered migration and register it in `SqliteDatabase`'s explicit startup list. SQLite replays that list on startup; D1 applies pending migrations through Wrangler.
- **Stock and concurrency:** Updates merge supplied fields and require `version` in the body; deletes take `?version=N`. Preserve the SQL version predicate and HTTP 409 for stale writes or constraint violations. Use the related resource for line items rather than submitting nested collections. Receiving completion and transfer approval have atomic, one-time stock effects enforced by SQL triggers, including immutability after completion or approval.
- **Lists and discovery:** `arrayList` in the contract selects a bare array versus the paginated envelope. Filters use scalar equality except `name`, `description`, `vendorItemName`, `fabric`, and `trim`, which match literal, case-insensitive substrings. `fabric` and `trim` are local JSON-backed item strings; size and color remain upstream strings. Item price bounds are exclusive and use the first non-null value of `currentPrice`, `salePrice`, and `regularPrice`; `inStockOnly=true` means positive stock, not confirmed try-on availability.
- **Storefront boundary:** `bridal-demo` joins `Item.retailerId` to `Company.retailerId` (strings), then `Location.companyId` to `Company.id` (integers). Item retailer IDs are optional and have no foreign key, so older items may not resolve to a showroom. Geocoding, distance search, and the public gown projection belong in the storefront backend. Keep the inventory token server-side: it grants access to all data, including contacts.

## Cloudflare workflow

- **Look up platform behavior:** The workspace's [Cloudflare Docs MCP server](mcp.json) provides current Workers, Containers, D1, and Wrangler references without account credentials. Use it for public documentation questions, not for project data or secrets. Use the repo's pinned Wrangler and `wrangler.jsonc` for this deployment.
- **Test the layer you changed:** Run the Java API against SQLite for application and SQL changes. Run the Worker checks for routing or gateway changes. Use `npm run dev` with local D1 and Docker when the change crosses the Worker/container boundary or affects bindings. CI also builds the Docker image.
- **Deploy only when requested:** Production deployment is manual. From the authorized network, use `npx wrangler d1 migrations list inventory-api --remote` to check for pending migrations. Review them and run `npm run db:migrate` if needed before deploying code that depends on them, including dependent storefront releases. Then run `npm run deploy`. See the [README](../README.md#cloudflare-setup) for network-restricted credentials and the prebuilt image option.
- **Verify the rollout:** Run `npx wrangler deployments status`, then `curl --fail --retry 10 --retry-all-errors --retry-delay 6 https://demo.jfunk42.com/inventory_api/health`. Health checks database readiness; also make an authenticated read on the affected resource. To investigate errors, run `npx wrangler tail inventory-api --format pretty` and reproduce the request.
