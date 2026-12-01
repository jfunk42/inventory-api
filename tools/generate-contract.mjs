import { mkdirSync, readFileSync, writeFileSync } from "node:fs";

// Extract interface field types, not upstream descriptions or implementation.
const source = JSON.parse(readFileSync(process.argv[2], "utf8"));
const resources = {
  items: ["Item", ["name"]],
  vendors: ["Vendor", ["name", "code"]],
  departments: ["Department", ["name", "code"]],
  colorGroups: ["ColorGroup", ["name"]],
  sizeGroups: ["SizeGroup", ["name"]],
  sizes: ["Size", ["size", "groupId"]],
  itemPictures: ["ItemPicture", ["inventoryItemId", "imageUrl"]],
  itemItemAttributes: ["ItemItemAttribute", ["itemId", "attributeId"]],
  itemTransferRequests: [
    "ItemTransferRequest",
    ["fromItemId", "toItemId", "quantity"],
  ],
  purchaseOrders: ["PurchaseOrder", ["vendorId"]],
  purchaseOrderItems: [
    "PurchaseOrderItem",
    ["purchaseOrderId", "inventoryItemId", "quantity"],
  ],
  receivingVouchers: ["ReceivingVoucher", ["vendorId"]],
  receivingVoucherItems: [
    "ReceivingVoucherItem",
    ["receivingVoucherId", "inventoryItemId", "quantity"],
  ],
  companies: ["Company", ["name", "retailerId"]],
  contacts: ["Contact", ["typeId"]],
  itemInterests: ["ItemInterest", ["contactId", "itemId"]],
  itemAddOns: ["ItemAddOn", ["itemId", "addOnId"]],
  leadTimes: ["LeadTime", ["name"]],
};
const auditFields = [
  "id",
  "version",
  "createdDate",
  "modifiedDate",
  "createdByUser",
  "modifiedByUser",
  "retailerId",
];
const selectedFields = {
  companies: [
    ...auditFields,
    "name",
    "address1",
    "address2",
    "city",
    "state",
    "zip",
    "emailAddress",
    "phoneNumber",
    "websiteAddress",
    "timeZoneId",
    "status",
    ...["mon", "tues", "wed", "thurs", "fri", "sat", "sun"].flatMap((day) => [
      `${day}Open`,
      `${day}Close`,
      `${day}Closed`,
    ]),
  ],
  contacts: [
    ...auditFields,
    "typeId",
    "firstName",
    "lastName",
    "emailAddress",
    "mobilePhoneNumber",
    "homePhoneNumber",
    "workPhoneNumber",
    "address1",
    "address2",
    "city",
    "state",
    "zip",
    "country",
    "eventDate",
    "eventType",
    "status",
  ],
};
const detailedResources = new Set([
  "companies",
  "contacts",
  "itemInterests",
  "itemAddOns",
  "leadTimes",
]);
function fieldSchema(value) {
  return Object.fromEntries(
    ["type", "format", "enum", "items", "minimum", "maximum"]
      .filter((key) => value[key] !== undefined)
      .map((key) => [
        key,
        key === "items" ? fieldSchema(value[key]) : value[key],
      ]),
  );
}
const contracts = {};
for (const [name, [schemaName, required]] of Object.entries(resources)) {
  const schema = source.components.schemas[schemaName];
  if (!schema) throw new Error(`Missing upstream schema ${schemaName}`);
  const fields = {};
  const fieldSchemas = {};
  for (const [field, value] of Object.entries(schema.properties)) {
    if (selectedFields[name] && !selectedFields[name].includes(field)) continue;
    if (
      detailedResources.has(name) &&
      (!value.type || (value.type === "array" && !value.items?.type))
    )
      continue;
    fields[field] = value.type ?? "object";
    if (detailedResources.has(name)) fieldSchemas[field] = fieldSchema(value);
  }
  for (const field of [...(selectedFields[name] ?? []), ...required]) {
    if (!(field in fields))
      throw new Error(`Missing selected field ${schemaName}.${field}`);
  }
  const response =
    source.paths[`/api/${name}/list`]?.post?.responses["200"]?.content;
  if (!response && !["companies", "itemAddOns", "leadTimes"].includes(name))
    throw new Error(`Missing upstream list response for ${name}`);
  const arrayList = Object.values(response ?? {}).some(
    (entry) => entry.schema?.type === "array",
  );
  contracts[name] = { schemaName, required, fields, arrayList };
  if (detailedResources.has(name)) {
    contracts[name].fieldSchemas = fieldSchemas;
    contracts[name].upstreamRequired = schema.required ?? [];
  }
}
const locationFields = {
  id: { type: "integer", format: "int64" },
  version: { type: "integer", format: "int32" },
  companyId: { type: "integer", format: "int64" },
  name: { type: "string" },
  address1: { type: "string" },
  address2: { type: "string" },
  city: { type: "string" },
  state: { type: "string" },
  zip: { type: "string" },
  country: { type: "string" },
  latitude: { type: "number", minimum: -90, maximum: 90 },
  longitude: { type: "number", minimum: -180, maximum: 180 },
  timeZoneId: { type: "string" },
  createdDate: { type: "string", format: "date-time" },
  modifiedDate: { type: "string", format: "date-time" },
};
// Local gown descriptors; no portable upstream fabric/trim attribute IDs exist.
Object.assign(contracts.items.fields, { fabric: "string", trim: "string" });
contracts.locations = {
  schemaName: "Location",
  required: ["companyId", "name", "address1", "city", "country"],
  fields: Object.fromEntries(
    Object.entries(locationFields).map(([field, value]) => [field, value.type]),
  ),
  arrayList: false,
  fieldSchemas: locationFields,
  upstreamRequired: [],
};
mkdirSync("src/main/resources", { recursive: true });
writeFileSync(
  "src/main/resources/contracts.json",
  JSON.stringify(contracts, null, 2) + "\n",
);
