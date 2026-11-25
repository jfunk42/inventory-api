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
};
const contracts = {};
for (const [name, [schemaName, required]] of Object.entries(resources)) {
  const schema = source.components.schemas[schemaName];
  if (!schema) throw new Error(`Missing upstream schema ${schemaName}`);
  const fields = {};
  for (const [field, value] of Object.entries(schema.properties)) {
    fields[field] = value.type ?? "object";
  }
  const response =
    source.paths[`/api/${name}/list`].post.responses["200"].content;
  const arrayList = Object.values(response).some(
    (entry) => entry.schema?.type === "array",
  );
  contracts[name] = { schemaName, required, fields, arrayList };
}
mkdirSync("src/main/resources", { recursive: true });
writeFileSync(
  "src/main/resources/contracts.json",
  JSON.stringify(contracts, null, 2) + "\n",
);
