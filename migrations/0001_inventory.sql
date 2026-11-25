CREATE TABLE IF NOT EXISTS vendors (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  code TEXT GENERATED ALWAYS AS (json_extract(data, '$.code')) STORED UNIQUE
);
CREATE TABLE IF NOT EXISTS departments (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  code TEXT GENERATED ALWAYS AS (json_extract(data, '$.code')) STORED UNIQUE
);
CREATE TABLE IF NOT EXISTS colorGroups (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1
);
CREATE TABLE IF NOT EXISTS sizeGroups (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  vendorId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.vendorId')) STORED REFERENCES vendors(id)
);
CREATE TABLE IF NOT EXISTS sizes (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  groupId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.groupId')) STORED NOT NULL REFERENCES sizeGroups(id)
);
CREATE TABLE IF NOT EXISTS items (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  vendorId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.vendorId')) STORED REFERENCES vendors(id),
  departmentId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.departmentId')) STORED REFERENCES departments(id),
  sizeGroupId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.sizeGroupId')) STORED REFERENCES sizeGroups(id),
  colorGroupId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.colorGroupId')) STORED REFERENCES colorGroups(id),
  color2GroupId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.color2GroupId')) STORED REFERENCES colorGroups(id),
  quantityOnHand INTEGER GENERATED ALWAYS AS (json_extract(data, '$.quantityOnHand')) STORED NOT NULL CHECK(quantityOnHand >= 0)
);
CREATE INDEX IF NOT EXISTS items_vendor ON items(vendorId);
CREATE INDEX IF NOT EXISTS items_department ON items(departmentId);
CREATE TABLE IF NOT EXISTS itemPictures (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  inventoryItemId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.inventoryItemId')) STORED NOT NULL REFERENCES items(id)
);
CREATE INDEX IF NOT EXISTS pictures_item ON itemPictures(inventoryItemId);
CREATE TABLE IF NOT EXISTS itemItemAttributes (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  itemId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.itemId')) STORED NOT NULL REFERENCES items(id)
);
CREATE TABLE IF NOT EXISTS purchaseOrders (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  vendorId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.vendorId')) STORED NOT NULL REFERENCES vendors(id),
  purchaseOrderNumber INTEGER GENERATED ALWAYS AS (json_extract(data, '$.purchaseOrderNumber')) STORED UNIQUE
);
CREATE TABLE IF NOT EXISTS purchaseOrderItems (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  purchaseOrderId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.purchaseOrderId')) STORED NOT NULL REFERENCES purchaseOrders(id),
  inventoryItemId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.inventoryItemId')) STORED NOT NULL REFERENCES items(id),
  quantity INTEGER GENERATED ALWAYS AS (json_extract(data, '$.quantity')) STORED NOT NULL CHECK(quantity > 0),
  quantityReceived INTEGER GENERATED ALWAYS AS (coalesce(json_extract(data, '$.quantityReceived'), 0)) STORED CHECK(quantityReceived >= 0 AND quantityReceived <= quantity)
);
CREATE INDEX IF NOT EXISTS po_items_parent ON purchaseOrderItems(purchaseOrderId);
CREATE TRIGGER IF NOT EXISTS po_received_identity_guard BEFORE UPDATE ON purchaseOrderItems
WHEN OLD.quantityReceived > 0 AND
  (NEW.inventoryItemId != OLD.inventoryItemId OR NEW.purchaseOrderId != OLD.purchaseOrderId)
BEGIN SELECT RAISE(ABORT, 'inventory_conflict: received order lines cannot change item or parent'); END;
CREATE TABLE IF NOT EXISTS receivingVouchers (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  vendorId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.vendorId')) STORED NOT NULL REFERENCES vendors(id),
  purchaseOrderId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.purchaseOrderId')) STORED REFERENCES purchaseOrders(id),
  receivingVoucherNumber INTEGER GENERATED ALWAYS AS (json_extract(data, '$.receivingVoucherNumber')) STORED UNIQUE,
  status TEXT GENERATED ALWAYS AS (json_extract(data, '$.status')) STORED NOT NULL
);
CREATE TABLE IF NOT EXISTS receivingVoucherItems (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  receivingVoucherId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.receivingVoucherId')) STORED NOT NULL REFERENCES receivingVouchers(id),
  inventoryItemId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.inventoryItemId')) STORED NOT NULL REFERENCES items(id),
  purchaseOrderItemId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.purchaseOrderItemId')) STORED REFERENCES purchaseOrderItems(id),
  quantity INTEGER GENERATED ALWAYS AS (json_extract(data, '$.quantity')) STORED NOT NULL CHECK(quantity > 0)
);
CREATE INDEX IF NOT EXISTS rv_items_parent ON receivingVoucherItems(receivingVoucherId);
CREATE TRIGGER IF NOT EXISTS rv_insert_guard BEFORE INSERT ON receivingVouchers
WHEN NEW.status = 'completed'
BEGIN SELECT RAISE(ABORT, 'Create a pending voucher before completing it'); END;
CREATE TRIGGER IF NOT EXISTS rv_update_guard BEFORE UPDATE ON receivingVouchers
WHEN OLD.status = 'completed'
BEGIN SELECT RAISE(ABORT, 'Completed vouchers are immutable'); END;
CREATE TRIGGER IF NOT EXISTS rv_delete_guard BEFORE DELETE ON receivingVouchers
WHEN OLD.status = 'completed'
BEGIN SELECT RAISE(ABORT, 'Completed vouchers are immutable'); END;
CREATE TRIGGER IF NOT EXISTS rvi_insert_guard BEFORE INSERT ON receivingVoucherItems
BEGIN
  SELECT RAISE(ABORT, 'Completed vouchers are immutable')
    WHERE (SELECT status FROM receivingVouchers WHERE id = NEW.receivingVoucherId) = 'completed';
  SELECT RAISE(ABORT, 'Purchase order line does not match item or vendor')
    WHERE NEW.purchaseOrderItemId IS NOT NULL AND NOT EXISTS (
      SELECT 1 FROM purchaseOrderItems p JOIN purchaseOrders po ON po.id = p.purchaseOrderId
      JOIN receivingVouchers rv ON rv.id = NEW.receivingVoucherId
      WHERE p.id = NEW.purchaseOrderItemId AND p.inventoryItemId = NEW.inventoryItemId
        AND po.vendorId = rv.vendorId AND (rv.purchaseOrderId IS NULL OR rv.purchaseOrderId = po.id)
    );
END;
CREATE TRIGGER IF NOT EXISTS rvi_update_guard BEFORE UPDATE ON receivingVoucherItems
BEGIN
  SELECT RAISE(ABORT, 'Completed vouchers are immutable')
    WHERE EXISTS (SELECT 1 FROM receivingVouchers WHERE id IN (OLD.receivingVoucherId, NEW.receivingVoucherId) AND status = 'completed');
  SELECT RAISE(ABORT, 'Purchase order line does not match item or vendor')
    WHERE NEW.purchaseOrderItemId IS NOT NULL AND NOT EXISTS (
      SELECT 1 FROM purchaseOrderItems p JOIN purchaseOrders po ON po.id = p.purchaseOrderId
      JOIN receivingVouchers rv ON rv.id = NEW.receivingVoucherId
      WHERE p.id = NEW.purchaseOrderItemId AND p.inventoryItemId = NEW.inventoryItemId
        AND po.vendorId = rv.vendorId AND (rv.purchaseOrderId IS NULL OR rv.purchaseOrderId = po.id)
    );
END;
CREATE TRIGGER IF NOT EXISTS rvi_delete_guard BEFORE DELETE ON receivingVoucherItems
WHEN (SELECT status FROM receivingVouchers WHERE id = OLD.receivingVoucherId) = 'completed'
BEGIN SELECT RAISE(ABORT, 'Completed vouchers are immutable'); END;
CREATE TRIGGER IF NOT EXISTS rv_complete_guard BEFORE UPDATE ON receivingVouchers
WHEN NEW.status = 'completed' AND OLD.status != 'completed'
BEGIN
  SELECT RAISE(ABORT, 'Cannot complete an empty voucher')
    WHERE NOT EXISTS (SELECT 1 FROM receivingVoucherItems WHERE receivingVoucherId = NEW.id);
  SELECT RAISE(ABORT, 'Receiving quantity exceeds purchase order quantity')
    WHERE EXISTS (
      SELECT 1 FROM receivingVoucherItems r JOIN purchaseOrderItems p ON p.id = r.purchaseOrderItemId
      WHERE r.receivingVoucherId = NEW.id
      GROUP BY p.id HAVING sum(r.quantity) + p.quantityReceived > p.quantity
    );
  SELECT RAISE(ABORT, 'Voucher and purchase order vendor must match')
    WHERE EXISTS (
      SELECT 1 FROM receivingVoucherItems r JOIN purchaseOrderItems p ON p.id = r.purchaseOrderItemId
      JOIN purchaseOrders po ON po.id = p.purchaseOrderId
      WHERE r.receivingVoucherId = NEW.id AND
        (p.inventoryItemId != r.inventoryItemId OR po.vendorId != NEW.vendorId
          OR (NEW.purchaseOrderId IS NOT NULL AND po.id != NEW.purchaseOrderId))
    );
END;
CREATE TRIGGER IF NOT EXISTS rv_complete AFTER UPDATE ON receivingVouchers
WHEN NEW.status = 'completed' AND OLD.status != 'completed'
BEGIN
  UPDATE items SET data = json_set(data, '$.quantityOnHand', quantityOnHand +
    (SELECT sum(quantity) FROM receivingVoucherItems WHERE receivingVoucherId = NEW.id AND inventoryItemId = items.id),
    '$.modifiedDate', strftime('%Y-%m-%dT%H:%M:%fZ', 'now')), version = version + 1
    WHERE id IN (SELECT inventoryItemId FROM receivingVoucherItems WHERE receivingVoucherId = NEW.id);
  UPDATE purchaseOrderItems SET data = json_set(data, '$.quantityReceived', quantityReceived +
    (SELECT sum(quantity) FROM receivingVoucherItems WHERE receivingVoucherId = NEW.id AND purchaseOrderItemId = purchaseOrderItems.id),
    '$.modifiedDate', strftime('%Y-%m-%dT%H:%M:%fZ', 'now')), version = version + 1
    WHERE id IN (SELECT purchaseOrderItemId FROM receivingVoucherItems WHERE receivingVoucherId = NEW.id);
END;
CREATE TABLE IF NOT EXISTS itemTransferRequests (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  fromItemId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.fromItemId')) STORED NOT NULL REFERENCES items(id),
  toItemId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.toItemId')) STORED NOT NULL REFERENCES items(id),
  quantity INTEGER GENERATED ALWAYS AS (json_extract(data, '$.quantity')) STORED NOT NULL CHECK(quantity > 0),
  status TEXT GENERATED ALWAYS AS (json_extract(data, '$.status')) STORED NOT NULL,
  CHECK(fromItemId != toItemId)
);
CREATE TRIGGER IF NOT EXISTS transfer_insert_guard BEFORE INSERT ON itemTransferRequests
WHEN NEW.status = 'approved'
BEGIN SELECT RAISE(ABORT, 'Create a pending transfer before approving it'); END;
CREATE TRIGGER IF NOT EXISTS transfer_update_guard BEFORE UPDATE ON itemTransferRequests
WHEN OLD.status = 'approved'
BEGIN SELECT RAISE(ABORT, 'Approved transfers are immutable'); END;
CREATE TRIGGER IF NOT EXISTS transfer_delete_guard BEFORE DELETE ON itemTransferRequests
WHEN OLD.status = 'approved'
BEGIN SELECT RAISE(ABORT, 'Approved transfers are immutable'); END;
CREATE TRIGGER IF NOT EXISTS transfer_approve AFTER UPDATE ON itemTransferRequests
WHEN NEW.status = 'approved' AND OLD.status != 'approved'
BEGIN
  UPDATE items SET data = json_set(data, '$.quantityOnHand', quantityOnHand - NEW.quantity,
    '$.modifiedDate', strftime('%Y-%m-%dT%H:%M:%fZ', 'now')), version = version + 1 WHERE id = NEW.fromItemId;
  UPDATE items SET data = json_set(data, '$.quantityOnHand', quantityOnHand + NEW.quantity,
    '$.modifiedDate', strftime('%Y-%m-%dT%H:%M:%fZ', 'now')), version = version + 1 WHERE id = NEW.toItemId;
END;
