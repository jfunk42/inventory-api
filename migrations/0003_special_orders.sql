CREATE TABLE IF NOT EXISTS posTransactions (
  id INTEGER PRIMARY KEY,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  retailerId TEXT GENERATED ALWAYS AS (json_extract(data, '$.retailerId')) STORED NOT NULL
);
CREATE TABLE IF NOT EXISTS posTransactionItems (
  id INTEGER PRIMARY KEY,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  transactionId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.transactionId')) STORED NOT NULL REFERENCES posTransactions(id),
  inventoryItemId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.inventoryItemId')) STORED NOT NULL REFERENCES items(id),
  quantity INTEGER GENERATED ALWAYS AS (json_extract(data, '$.quantity')) STORED NOT NULL CHECK(quantity > 0),
  purchaseOrderItemId INTEGER UNIQUE REFERENCES purchaseOrderItems(id)
);
CREATE INDEX IF NOT EXISTS pos_transaction_lines ON posTransactionItems(transactionId);

CREATE TRIGGER IF NOT EXISTS special_order_link AFTER INSERT ON purchaseOrderItems
WHEN json_extract(NEW.data, '$.retailerId') = 'bridal-demo:purchasing'
  AND json_extract(NEW.data, '$.transactionItemId') IS NOT NULL
BEGIN
  UPDATE posTransactionItems
  SET purchaseOrderItemId = NEW.id, version = version + 1
  WHERE id = json_extract(NEW.data, '$.transactionItemId')
    AND transactionId = json_extract(NEW.data, '$.transactionId')
    AND purchaseOrderItemId IS NULL
    AND inventoryItemId = NEW.inventoryItemId AND quantity = NEW.quantity
    AND EXISTS (
      SELECT 1 FROM posTransactions t, purchaseOrders p, items i
      WHERE t.id = transactionId AND t.retailerId = 'bridal-demo:purchasing'
        AND json_extract(t.data, '$.typeDescription') = 'Special Order'
        AND coalesce(json_extract(t.data, '$.cancel'), 0) = 0
        AND p.id = NEW.purchaseOrderId AND i.id = NEW.inventoryItemId
        AND i.vendorId = p.vendorId
        AND json_extract(p.data, '$.retailerId') = t.retailerId
        AND json_extract(p.data, '$.status') = 'pending'
    );
  SELECT CASE WHEN changes() != 1 THEN RAISE(ABORT, 'inventory_conflict: order line is no longer eligible') END;
END;

CREATE TRIGGER IF NOT EXISTS special_order_link_guard BEFORE UPDATE ON purchaseOrderItems
WHEN EXISTS (SELECT 1 FROM posTransactionItems WHERE purchaseOrderItemId = OLD.id)
  AND (NEW.inventoryItemId != OLD.inventoryItemId OR NEW.purchaseOrderId != OLD.purchaseOrderId
    OR NEW.quantity != OLD.quantity
    OR json_extract(NEW.data, '$.transactionItemId') IS NOT json_extract(OLD.data, '$.transactionItemId')
    OR json_extract(NEW.data, '$.transactionId') IS NOT json_extract(OLD.data, '$.transactionId'))
BEGIN SELECT RAISE(ABORT, 'inventory_conflict: linked order lines cannot change identity or quantity'); END;
