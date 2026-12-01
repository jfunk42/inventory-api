import { readFileSync, writeFileSync } from "node:fs";

const contracts = JSON.parse(
  readFileSync("src/main/resources/contracts.json", "utf8"),
);
const managed = new Set([
  "lineItems",
  "sizes",
  "sizeGroups",
  "colorGroups",
  "vendor",
  "additionalImages",
  "attributes",
]);
const readonly = new Set([
  "id",
  "version",
  "createdDate",
  "modifiedDate",
  "quantityReceived",
]);
const schemas = {
  Error: {
    type: "object",
    properties: { error: { type: "string" } },
    required: ["error"],
  },
};
const ref = (name) => ({ $ref: `#/components/schemas/${name}` });
const response = (schema, description = "Success") => ({
  description,
  content: { "application/json": { schema } },
});
const errors = Object.fromEntries(
  [400, 401, 404, 409, 413, 503].map((code) => [
    code,
    response(ref("Error"), `HTTP ${code}`),
  ]),
);
const parameter = (name, location, schema, required = false) => ({
  name,
  in: location,
  required,
  schema,
});
const idParam = parameter("id", "path", { type: "integer", minimum: 1 }, true);
const listParams = [
  parameter("page", "query", { type: "integer", minimum: 1, default: 1 }),
  parameter("size", "query", {
    type: "integer",
    minimum: 1,
    maximum: 500,
    default: 500,
  }),
  parameter("sortField", "query", { type: "string", default: "id" }),
  parameter("sortDirection", "query", {
    type: "string",
    enum: ["asc", "desc"],
    default: "asc",
  }),
];
const request = (schema) => ({
  required: true,
  content: { "application/json": { schema } },
});
const paths = {};
const resourceDescriptions = {
  items:
    "BridalLive Item fields with optional local string extensions fabric and trim. These descriptors are not upstream attribute IDs. Existing color and color2 remain unchanged.",
  companies:
    "Selected BridalLive Company showroom fields. Local collection CRUD; upstream exposes GET /api/company, not this multi-showroom collection. retailerId is a unique string, not Company.id.",
  contacts:
    "Minimal BridalLive Contact fields, including required typeId and the upstream eventType enum. No CRM, POS, appointment or payment-profile subsystem.",
  itemInterests:
    "BridalLive ItemInterest scalar fields and retailerIds. contactId and itemId are local required foreign keys. Nested contact, sizeGroup, sizes and favorites are not stored.",
  itemAddOns:
    "BridalLive ItemAddOn fields. Local standalone CRUD; upstream does not expose a matching standalone collection. addOnId is an opaque upstream identifier, not a local catalog foreign key.",
  leadTimes:
    "BridalLive LeadTime scalar fields and retailerIds. Local standalone CRUD; upstream does not expose a matching standalone collection. Nested item is omitted. Stored delivery guidance only: no automatic calculation or guarantee.",
  locations:
    "Local extension, not a BridalLive model. One location per company, linked by companyId (not retailerId). Coordinates are optional but must be provided or cleared together, in WGS84 decimal degrees. No geocoding or distance search.",
};
for (const [resource, contract] of Object.entries(contracts)) {
  const name = contract.schemaName;
  const properties = Object.fromEntries(
    Object.entries(contract.fields).map(([key, type]) => [
      key,
      {
        type,
        ...(type === "array" ? { items: {} } : {}),
        ...contract.fieldSchemas?.[key],
        nullable: true,
      },
    ]),
  );
  schemas[name] = {
    type: "object",
    properties,
    ...(resourceDescriptions[resource]
      ? {
          description: resourceDescriptions[resource],
          "x-upstream-required": contract.upstreamRequired,
        }
      : {}),
  };
  const writable = Object.fromEntries(
    Object.entries(properties)
      .filter(([key]) => !managed.has(key) && !readonly.has(key))
      .map(([key, value]) => [
        key,
        {
          ...value,
          nullable: !contract.required.includes(key),
          ...(contract.fieldSchemas &&
          contract.required.includes(key) &&
          value.type === "integer"
            ? { minimum: 1 }
            : {}),
        },
      ]),
  );
  schemas[`${name}Create`] = {
    type: "object",
    additionalProperties: false,
    properties: writable,
    required: contract.required,
  };
  schemas[`${name}Update`] = {
    type: "object",
    additionalProperties: false,
    properties: {
      ...writable,
      id: { type: "integer", minimum: 1 },
      version: { type: "integer", minimum: 1 },
    },
    required: ["version"],
  };
  const listSchema = contract.arrayList
    ? { type: "array", items: ref(name) }
    : {
        type: "object",
        properties: {
          page: { type: "integer" },
          size: { type: "integer" },
          total: { type: "integer" },
          sortField: { type: "string" },
          sortDirection: { type: "string" },
          result: { type: "array", items: ref(name) },
        },
      };
  schemas[`${name}List`] = listSchema;
  paths[`/api/${resource}`] = {
    get: {
      tags: [resource],
      summary: "List records",
      parameters:
        resource === "items"
          ? [
              ...listParams,
              parameter("inStockOnly", "query", { type: "boolean" }),
            ]
          : listParams,
      responses: { 200: response(ref(`${name}List`)), ...errors },
    },
    post: {
      tags: [resource],
      summary: "Create record",
      requestBody: request(ref(`${name}Create`)),
      responses: { 201: response(ref(name)), ...errors },
    },
  };
  paths[`/api/${resource}/list`] = {
    post: {
      tags: [resource],
      summary: "Filter and paginate records",
      description:
        "Scalar filters match exactly, except name, description, vendorItemName, fabric, and trim use case-insensitive substring matching. Pages are 1-based." +
        (resource === "items"
          ? " priceMoreThan and priceLessThan are exclusive non-negative int32 bounds on currentPrice, falling back to salePrice then regularPrice; items without any price are excluded when a bound is supplied. inStockOnly=true requires quantityOnHand > 0. sample=true and stock do not confirm try-on availability."
          : ""),
      parameters:
        resource === "items"
          ? [
              ...listParams,
              parameter("inStockOnly", "query", { type: "boolean" }),
            ]
          : listParams,
      requestBody: request({
        type: "object",
        additionalProperties: false,
        properties: Object.fromEntries(
          Object.entries(properties)
            .filter(([, value]) => !["object", "array"].includes(value.type))
            .map(([key, value]) => [
              key,
              resource === "items" &&
              ["priceMoreThan", "priceLessThan"].includes(key)
                ? {
                    ...value,
                    format: "int32",
                    minimum: 0,
                    maximum: 2147483647,
                    nullable: false,
                  }
                : value,
            ]),
        ),
      }),
      responses: { 200: response(ref(`${name}List`)), ...errors },
    },
  };
  paths[`/api/${resource}/{id}`] = {
    get: {
      tags: [resource],
      summary: "Read record",
      parameters: [idParam],
      responses: { 200: response(ref(name)), ...errors },
    },
    put: {
      tags: [resource],
      summary: "Merge record fields using optimistic locking",
      parameters: [idParam],
      requestBody: request(ref(`${name}Update`)),
      responses: { 200: response(ref(name)), ...errors },
    },
    delete: {
      tags: [resource],
      summary: "Delete unreferenced record using optimistic locking",
      parameters: [
        idParam,
        parameter("version", "query", { type: "integer", minimum: 1 }, true),
      ],
      responses: { 204: { description: "Deleted" }, ...errors },
    },
  };
}
for (const report of [
  "onHand",
  "belowReorderPoint",
  "withoutPictures",
  "recentlyAdded",
]) {
  const dates = report === "recentlyAdded" ? "/{startDate}/{endDate}" : "";
  const parameters = [
    parameter(
      "departmentId",
      "path",
      { type: "integer", minimum: 0, description: "0 means all" },
      true,
    ),
    parameter(
      "vendorId",
      "path",
      { type: "integer", minimum: 0, description: "0 means all" },
      true,
    ),
    parameter(
      "status",
      "path",
      { type: "string", description: "all means all statuses" },
      true,
    ),
    ...listParams,
  ];
  if (dates)
    parameters.push(
      parameter("startDate", "path", { type: "string", format: "date" }, true),
      parameter("endDate", "path", { type: "string", format: "date" }, true),
    );
  paths[`/api/items/${report}/{departmentId}/{vendorId}/{status}${dates}`] = {
    get: {
      tags: ["items"],
      summary: report,
      parameters,
      responses: { 200: response(ref("ItemList")), ...errors },
    },
  };
}
paths["/api/items/duplicate/{itemId}/{employeeId}"] = {
  get: {
    tags: ["items"],
    summary: "Duplicate item with zero on-hand stock",
    description:
      "Compatibility operation: this GET creates a record. employeeId is validated but not persisted; there is no employee subsystem.",
    parameters: ["itemId", "employeeId"].map((name) =>
      parameter(name, "path", { type: "integer", minimum: 1 }, true),
    ),
    responses: { 201: response(ref("Item")), ...errors },
  },
};
paths["/api/receivingVouchers/{id}/complete"] = {
  put: {
    tags: ["receivingVouchers"],
    summary: "Atomically receive stock and update PO received quantities",
    parameters: [idParam],
    requestBody: request({
      type: "object",
      additionalProperties: false,
      required: ["version"],
      properties: { version: { type: "integer", minimum: 1 } },
    }),
    responses: { 200: response(ref("ReceivingVoucher")), ...errors },
  },
};
paths["/health"] = {
  get: {
    summary: "Database readiness",
    security: [],
    responses: {
      200: response({
        type: "object",
        properties: { status: { type: "string" } },
      }),
      503: errors[503],
    },
  },
};
const document = {
  openapi: "3.0.3",
  info: {
    title: "Inventory API",
    version: "1.0.0",
    description:
      "Standalone Java inventory CRUD API for inventory, purchasing, receiving, stock transfers and gown-discovery records. Selected BridalLive interface fields are reused; local CRUD routes and Location are documented extensions, not full upstream parity. Completed receiving vouchers and approved transfers are immutable. Authentication uses a deployment-specific backend token, not per-customer or per-retailer authorization.",
  },
  servers: [{ url: "/inventory_api" }],
  security: [{ token: [] }, { bearer: [] }],
  paths,
  components: {
    securitySchemes: {
      token: { type: "apiKey", in: "header", name: "token" },
      bearer: { type: "http", scheme: "bearer" },
    },
    schemas,
  },
};
writeFileSync(
  "src/main/resources/openapi.json",
  JSON.stringify(document, null, 2) + "\n",
);
