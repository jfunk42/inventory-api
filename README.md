# Inventory API

Standalone Java 17 CRUD API for inventory, purchasing, receiving, and stock transfers.

**Live API:** `https://demo.jfunk42.com/inventory_api/`

**Deployment status:** Deployed on Cloudflare Containers with the `inventory-api`
D1 database and migration `0001_inventory.sql`. Hosted CRUD checks passed for all
13 resources, including authentication, optimistic locking, foreign keys, stock
reports, duplication, and persistence after the container inactivity interval.
All test records were removed. Only `/inventory_api/` and its documented routes
respond on the new Worker custom domain; unrelated paths return 404.
Existing websites and services are unchanged.
Credentials remain outside Git. This workspace's API token is stored in the
protected `../../.config/cloudflare/inventory-api.env` file, not in the repository.

## Architecture

Cloudflare route → Worker → Java Cloudflare Container → private D1 gateway → Cloudflare D1.

Application logic, validation, CRUD, filtering, and API responses are Java.
The small TypeScript Worker provides the routing and bindings needed to host Java on
Cloudflare, since Workers cannot execute PHP or Java directly. SQL triggers make
receiving and stock transfers atomic. The container has no public Internet egress
and receives no Cloudflare account credentials; it calls `http://inventory.d1/query`,
intercepted by an internal Worker entrypoint using the D1 binding.

Containers can sleep after 60 seconds of inactivity. D1 persists independently
of container restarts. A single named container serves this initial demo; cold starts
and additional Containers charges apply. Container filesystems are not used for
production persistence.

Workers Paid is active. The $5/month base plan includes limited container usage
(25 GiB-hours of memory, 375 vCPU-minutes, and 200 GB-hours of disk per month).
Usage above the included allocations is billed separately. The `lite` instance
and 60-second inactivity timeout reduce usage but do not enforce a hard spending cap.
The approved demo budget is $20/month; no account-wide billing limit is configured
because it could also interrupt existing services and would not cover all products.

## Implemented scope

CRUD resources: `items`, `vendors`, `departments`, `colorGroups`, `sizeGroups`,
`sizes`, `itemPictures`, `itemItemAttributes`, `itemTransferRequests`, `purchaseOrders`,
`purchaseOrderItems`, `receivingVouchers`, and `receivingVoucherItems`.

| Method | Path relative to the API base                                                       | Behavior                                                                      |
| ------ | ----------------------------------------------------------------------------------- | ----------------------------------------------------------------------------- |
| GET    | `/`                                                                                 | Public usage documentation                                                    |
| GET    | `/openapi.json`                                                                     | Public specification of implemented operations                                |
| GET    | `/health`                                                                           | Public database readiness                                                     |
| POST   | `/api/{resource}`                                                                   | Create; returns 201                                                           |
| GET    | `/api/{resource}`                                                                   | List (convenience extension)                                                  |
| POST   | `/api/{resource}/list`                                                              | Filter and paginate                                                           |
| GET    | `/api/{resource}/{id}`                                                              | Read                                                                          |
| PUT    | `/api/{resource}/{id}`                                                              | Merge supplied fields; latest `version` required                              |
| DELETE | `/api/{resource}/{id}?version=N`                                                    | Delete; returns 204                                                           |
| GET    | `/api/items/onHand/{departmentId}/{vendorId}/{status}`                              | Positive stock                                                                |
| GET    | `/api/items/belowReorderPoint/{departmentId}/{vendorId}/{status}`                   | Low stock                                                                     |
| GET    | `/api/items/withoutPictures/{departmentId}/{vendorId}/{status}`                     | Items with no picture records                                                 |
| GET    | `/api/items/recentlyAdded/{departmentId}/{vendorId}/{status}/{startDate}/{endDate}` | Created within inclusive UTC calendar dates                                   |
| GET    | `/api/items/duplicate/{itemId}/{employeeId}`                                        | Copy item with zero stock                                                     |
| PUT    | `/api/receivingVouchers/{id}/complete`                                              | Complete receiving once; atomically increase stock and PO received quantities |

All data endpoints require `token: YOUR_API_TOKEN` or
`Authorization: Bearer YOUR_API_TOKEN`. This is your own deployment token.
There is no unauthenticated write access or built-in demo credential.

Lists use `page=1`, `size=500` (maximum 500), `sortField=id`, and
`sortDirection=asc`. Array-valued list resources return arrays;
other lists return `{page,size,sortField,sortDirection,total,result}`.
Filters use scalar equality, except `name`, `description`, and `vendorItemName`,
which use case-insensitive literal substring matching. Report department/vendor
IDs of `0` and status `all` mean no filter. Dates use `YYYY-MM-DD`.

IDs are per-resource integers, generated by the database. Updates and deletes use
optimistic locking, returning 409 for stale versions or violated database constraints.
Parent references use real foreign keys; delete dependent records first. Inputs
are bounded to 1 MiB and validated against the extracted interface field types.
Managed nested relations such as `lineItems` are rejected: use the corresponding
line-item CRUD resource with its parent ID.

Create receiving vouchers in `pending` status, add positive-quantity lines, then
complete with `{"version":1}`. Linked PO lines must match the item and vendor;
over-receiving is rejected. Received quantities are read-only. Completed vouchers
and their lines cannot be edited or deleted. Approve a pending transfer with
`{"version":1,"status":"approved"}`; it moves stock once, rejects insufficient stock,
and becomes immutable. Transfers are between inventory records, not a full
multi-retailer permission/location system.

This initial API does **not** implement imports, physical-inventory scanning,
POS/sales/contacts, financial calculations, marketplace synchronization,
multi-tenant authorization, image-file uploads, or the other specialized upstream
actions. Pictures store URL metadata only. Purchase order and voucher totals are
not calculated; CRUD does not imply complete purchasing/accounting workflow parity.
The compatibility duplicate GET creates a record; `employeeId` is validated but
not associated with an employee subsystem. The hosted OpenAPI document is the
authoritative list of supported operations and deliberate compatibility differences.

## Local development

Requires JDK 17+ and Maven; Java-only development does not need Docker or Cloudflare.

```sh
mvn verify
umask 077
export INVENTORY_API_TOKEN="$(openssl rand -hex 32)"
java -jar target/inventory-api-1.0.0.jar
```

On this workspace's Mac, if Maven's inherited `JAVA_HOME` is invalid, use:

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
```

The API is at `http://localhost:8080/inventory_api/`. SQLite uses the ignored
`inventory.db` by default. Override with `SQLITE_URL=jdbc:sqlite:/absolute/path.db`
and `PORT=8081` as needed. No seed or production data is bundled.
Use the ID returned by create for later operations; the example ID `1` is not
guaranteed in a database that has already been used.

```sh
export BASE=http://localhost:8080/inventory_api
curl --fail -X POST "$BASE/api/items" \
  -H "token: $INVENTORY_API_TOKEN" -H 'Content-Type: application/json' \
  -d '{"name":"Sample gown","quantityOnHand":2,"reorderPoint":3}'
curl --fail -X POST "$BASE/api/items/list?size=25" \
  -H "token: $INVENTORY_API_TOKEN" -H 'Content-Type: application/json' \
  -d '{"name":"gown"}'
curl --fail -X PUT "$BASE/api/items/1" \
  -H "token: $INVENTORY_API_TOKEN" -H 'Content-Type: application/json' \
  -d '{"version":1,"quantityOnHand":4}'
curl --fail -X DELETE "$BASE/api/items/1?version=2" \
  -H "token: $INVENTORY_API_TOKEN"
```

Worker checks need Node 22.12+:

```sh
npm ci
npm run types
npm run typecheck
npm test
npm run lint
```

Format with `mvn spotless:apply` and `npm run format`. CI verifies Java tests,
formatting, Worker types/tests, and the Docker build. Full Worker/Container local
development requires Docker and a supported Workers runtime (macOS 13.5+ or Linux).
Create an ignored `.dev.vars` containing your local `INVENTORY_API_TOKEN`, then
run `npm run dev`. Initialize its local D1 database with
`npx wrangler d1 migrations apply inventory-api --local`.

## Cloudflare setup

1. Enable Workers Paid/Containers in the intended Cloudflare account (already active
   for this deployment). Authenticate
   with `npx wrangler login`, or use an account-scoped API token. Containers, Workers
   scripts, D1, and route management permissions are needed for deployment.
2. Ensure `jfunk42.com` is an active zone in that account. Deployment creates the
   `demo.jfunk42.com` Worker custom domain and its certificate automatically.
   Do not replace existing websites or API services.
   If the demo host already has DNS records, review them before replacing anything.
3. The database for the current account already exists, with its non-secret ID
   configured in `wrangler.jsonc`. Do not create a second database for this account.
   For a fresh account, run `npx wrangler d1 create inventory-api` and replace the
   configured `database_id` with the returned ID.
4. Run `npm run db:migrate` to apply the D1 schema.
5. Create a random token locally; keep it in a password manager. Deploy the Worker
   and secret together for the initial deployment:

   ```sh
   umask 077
   export INVENTORY_API_TOKEN="$(openssl rand -hex 32)"
   printf '{"INVENTORY_API_TOKEN":"%s"}\n' "$INVENTORY_API_TOKEN" > .dev.vars.json
   node tools/check-deployment.mjs
   npx wrangler deploy --secrets-file .dev.vars.json
   rm .dev.vars.json
   ```

   `.dev.vars.json` is gitignored. Docker must be running, with a modern Docker CLI
   and the Buildx plugin available, to build the Linux image.
   Subsequent deployments can use `npm run deploy`; Cloudflare retains the secret.
   To rotate the token, use `npx wrangler secret put INVENTORY_API_TOKEN` and restart
   the named container so its process receives the new environment.

6. Verify `curl --fail https://demo.jfunk42.com/inventory_api/health`, then verify
   authenticated create/read/update/delete using the examples above with the hosted
   base URL. Unauthenticated `/api/items` must return 401. Confirm existing
   websites and API services still work.

For GitHub Actions deployment, configure the `production` environment with
`CLOUDFLARE_API_TOKEN` and
`CLOUDFLARE_ACCOUNT_ID` secrets. The deployment token is not the inventory API token.
Complete the initial Worker/secret setup above, then use the manual
**Deploy Cloudflare** workflow. Deployment is not triggered automatically by pushes.
GitHub deployment secrets must be configured separately.

## Contract regeneration

The checked-in `contracts.json` contains only inventory field names/types, extracted
from the referenced public API interface, without upstream descriptions. Runtime
does not contact external inventory services. To intentionally refresh the interface:

```sh
node tools/generate-contract.mjs /path/to/inventory-swagger.json
node tools/generate-openapi.mjs
```

Review changes and run the checks before deployment. This API's own generated
`openapi.json` documents only implemented routes, rather than advertising the
entire upstream specification.
