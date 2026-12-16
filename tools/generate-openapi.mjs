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
const positiveId = { type: "integer", minimum: 1 };
const idField = (name) => parameter(name, "path", positiveId, true);
const employeeAndNotes = [
  idField("employeeId"),
  parameter("copyNotes", "path", { type: "boolean", enum: [false] }, true),
];
const sourceLine = {
  type: "object",
  required: ["id"],
  properties: { id: positiveId },
};
schemas.POSTransactionItem = {
  type: "object",
  required: [
    "id",
    "inventoryItemId",
    "itemVendorId",
    "quantity",
    "inventoryItem",
  ],
  properties: {
    id: positiveId,
    transactionId: positiveId,
    inventoryItemId: positiveId,
    itemVendorId: positiveId,
    itemDepartmentId: { type: "integer", minimum: 0 },
    vendorName: { type: "string" },
    quantity: positiveId,
    itemColor: { type: "string" },
    itemSize: { type: "string" },
    purchaseOrderId: { ...positiveId, nullable: true },
    purchaseOrderItemId: { ...positiveId, nullable: true },
    inventoryItem: ref("Item"),
  },
};
schemas.POSTransaction = {
  type: "object",
  required: ["id", "trxNumber", "retailerId", "lineItems"],
  properties: {
    id: positiveId,
    trxNumber: positiveId,
    originalTrxNumber: positiveId,
    retailerId: { type: "string" },
    contactId: positiveId,
    contactName: { type: "string" },
    eventContactId: positiveId,
    eventContactName: { type: "string" },
    employeeName: { type: "string" },
    createdByUser: { type: "string" },
    eventDate: { type: "string", format: "date-time" },
    orderDate: { type: "string", format: "date-time" },
    totalAmount: { type: "number" },
    balanceDue: { type: "number" },
    percentPaid: { type: "number" },
    lineItems: { type: "array", items: ref("POSTransactionItem") },
  },
};
paths["/api/posTransactions/unissuedSpecialOrders"] = {
  get: {
    tags: ["posTransactions"],
    summary:
      "List demo special orders with at least one unlinked eligible line",
    parameters: [
      ...listParams,
      ...["departmentId", "vendorId", "eventContactId"].map((name) =>
        parameter(name, "query", positiveId),
      ),
      ...["eventDateStart", "eventDateEnd"].map((name) =>
        parameter(name, "query", { type: "string", format: "date-time" }),
      ),
    ],
    responses: {
      200: response({
        type: "object",
        properties: {
          page: positiveId,
          size: positiveId,
          total: { type: "integer", minimum: 0 },
          sortField: { type: "string", enum: ["id"] },
          sortDirection: { type: "string", enum: ["asc", "desc"] },
          result: { type: "array", items: ref("POSTransaction") },
        },
      }),
      ...errors,
    },
  },
};
paths["/api/posTransactions/{id}"] = {
  get: {
    tags: ["posTransactions"],
    summary: "Read a demo special order and its PO links",
    parameters: [idParam],
    responses: { 200: response(ref("POSTransaction")), ...errors },
  },
};
paths["/api/posTransactions"] = {
  post: {
    tags: ["posTransactions"],
    summary: "Create a fictional special order from provisioned demo gowns",
    requestBody: request({
      type: "object",
      additionalProperties: false,
      required: [
        "retailerId",
        "typeDescription",
        "contactId",
        "employeeId",
        "percentPaid",
        "orderDate",
        "eventDate",
        "lineItems",
      ],
      properties: {
        retailerId: { type: "string", enum: ["bridal-demo:purchasing"] },
        typeDescription: { type: "string", enum: ["Special Order"] },
        contactId: { ...positiveId, maximum: 4 },
        employeeId: { ...positiveId, maximum: 4 },
        percentPaid: { type: "integer", minimum: 0, maximum: 100 },
        orderDate: { type: "string", format: "date-time" },
        eventDate: { type: "string", format: "date-time" },
        lineItems: {
          type: "array",
          minItems: 1,
          maxItems: 12,
          items: {
            type: "object",
            additionalProperties: false,
            required: ["itemVendorItemName", "itemSize", "quantity"],
            properties: {
              itemVendorItemName: {
                type: "string",
                pattern: "^bridal-demo:builder-[0-4]$",
              },
              itemSize: { type: "string", pattern: "^([2468]|1[02468]|20)$" },
              quantity: { ...positiveId, maximum: 10 },
            },
          },
        },
      },
    }),
    responses: { 201: response(ref("POSTransaction")), ...errors },
  },
};
paths["/api/purchaseOrders/createForTrxItems/{employeeId}/{copyNotes}"] = {
  post: {
    tags: ["purchaseOrders"],
    summary:
      "Create one pending PO and atomically link selected same-vendor demo lines",
    parameters: employeeAndNotes,
    requestBody: request({
      type: "array",
      minItems: 1,
      maxItems: 100,
      items: sourceLine,
    }),
    responses: {
      200: response({ type: "array", items: ref("POSTransactionItem") }),
      ...errors,
    },
  },
};
paths[
  "/api/purchaseOrders/{id}/addTransactionItem/{contactId}/{employeeId}/{copyNotes}"
] = {
  post: {
    tags: ["purchaseOrders"],
    summary: "Create and link a line on a compatible pending demo PO",
    parameters: [idParam, idField("contactId"), ...employeeAndNotes],
    requestBody: request(sourceLine),
    responses: { 200: response(ref("POSTransactionItem")), ...errors },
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
