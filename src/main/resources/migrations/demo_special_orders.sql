INSERT OR IGNORE INTO vendors(data) VALUES
  ('{"code":"bridal-demo:atelier","name":"Sample Atelier"}'),
  ('{"code":"bridal-demo:veil","name":"Sample Veil Studio"}');
INSERT OR IGNORE INTO departments(data) VALUES
  ('{"code":"bridal-demo:gowns","name":"Gowns"}'),
  ('{"code":"bridal-demo:accessories","name":"Accessories"}');
INSERT INTO items(data)
SELECT json_object('vendorItemName', f.marker, 'vendorId', v.id, 'departmentId', d.id,
  'name', f.name, 'fabric', f.fabric, 'color', f.color, 'trim', f.trim, 'silhouette', f.silhouette,
  'quantityOnHand', 4, 'retailerId', 'bridal-demo:purchasing')
FROM (
  SELECT 'bridal-demo:po-satin' AS marker, 'Satin sample gown' AS name, 'Satin' AS fabric,
    'Ivory' AS color, 'Pearls' AS trim, 'A-line' AS silhouette,
    'bridal-demo:atelier' AS vendor, 'bridal-demo:gowns' AS department
  UNION ALL SELECT 'bridal-demo:po-lace', 'Lace sample gown', 'Lace', 'Champagne', 'Applique', 'Fit & flare', 'bridal-demo:atelier', 'bridal-demo:gowns'
  UNION ALL SELECT 'bridal-demo:po-veil', 'Tulle sample veil', 'Tulle', 'Blush', 'Scalloped', NULL, 'bridal-demo:veil', 'bridal-demo:accessories'
) f JOIN vendors v ON v.code = f.vendor JOIN departments d ON d.code = f.department
WHERE NOT EXISTS (SELECT 1 FROM items WHERE json_extract(data, '$.vendorItemName') = f.marker);
INSERT OR IGNORE INTO posTransactions(id, data) VALUES
  (900001, '{"retailerId":"bridal-demo:purchasing","typeDescription":"Special Order","trxNumber":101,"originalTrxNumber":501,"orderDate":"2026-01-15T00:00:00Z","eventDate":"2027-06-20T00:00:00Z","contactId":1,"contactName":"Sample Contact A","eventContactId":1,"eventContactName":"Sample Event A","employeeName":"Studio Associate","createdByUser":"demo-studio","totalAmount":2080,"balanceDue":0,"percentPaid":100}'),
  (900002, '{"retailerId":"bridal-demo:purchasing","typeDescription":"Special Order","trxNumber":102,"originalTrxNumber":502,"orderDate":"2026-01-16T00:00:00Z","eventDate":"2027-08-20T00:00:00Z","contactId":2,"contactName":"Sample Contact B","eventContactId":2,"eventContactName":"Sample Event B","employeeName":"Sample Associate","createdByUser":"demo-studio","totalAmount":1800,"balanceDue":900,"percentPaid":50}');
INSERT OR IGNORE INTO posTransactionItems(id, data)
SELECT f.id, json_object('transactionId', f.orderId, 'inventoryItemId', i.id, 'quantity', f.qty,
  'itemColor', json_extract(i.data, '$.color'))
FROM (
  SELECT 910001 AS id, 900001 AS orderId, 'bridal-demo:po-satin' AS marker, 1 AS qty
  UNION ALL SELECT 910002, 900001, 'bridal-demo:po-lace', 1
  UNION ALL SELECT 910003, 900001, 'bridal-demo:po-veil', 2
  UNION ALL SELECT 910004, 900002, 'bridal-demo:po-satin', 1
) f JOIN items i ON json_extract(i.data, '$.vendorItemName') = f.marker;
INSERT INTO purchaseOrders(data)
SELECT json_object('vendorId', id, 'purchaseOrderNumber', 900001, 'status', 'pending',
  'retailerId', 'bridal-demo:purchasing', 'vendorName', 'Sample Atelier')
FROM vendors WHERE code = 'bridal-demo:atelier'
  AND NOT EXISTS (SELECT 1 FROM purchaseOrders WHERE purchaseOrderNumber = 900001);
