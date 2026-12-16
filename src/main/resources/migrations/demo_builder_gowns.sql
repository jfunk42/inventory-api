INSERT INTO items(data)
SELECT json_object('vendorItemName', f.marker, 'vendorId', v.id, 'departmentId', d.id,
  'name', f.name, 'fabric', f.fabric, 'color', f.color, 'trim', f.trim, 'silhouette', f.silhouette,
  'currentPrice', f.price, 'quantityOnHand', 0, 'retailerId', 'bridal-demo:purchasing')
FROM (
  SELECT 'bridal-demo:builder-0' AS marker, 'Moonlit Satin' AS name, 'Satin' AS fabric,
    'Ivory' AS color, 'Pearls' AS trim, 'A-line' AS silhouette, 1620 AS price, 'bridal-demo:atelier' AS vendor
  UNION ALL SELECT 'bridal-demo:builder-1', 'Garden Lace', 'Lace', 'Champagne', 'Applique', 'Fit and flare', 1900, 'bridal-demo:veil'
  UNION ALL SELECT 'bridal-demo:builder-2', 'Cloud Tulle', 'Tulle', 'Blush', 'Beading', 'Ball gown', 2200, 'bridal-demo:atelier'
  UNION ALL SELECT 'bridal-demo:builder-3', 'City Crepe', 'Crepe', 'Ivory', 'Buttons', 'Sheath', 1425, 'bridal-demo:veil'
  UNION ALL SELECT 'bridal-demo:builder-4', 'Orchard Satin', 'Satin', 'Champagne', 'Applique', 'A-line', 1800, 'bridal-demo:veil'
) f JOIN vendors v ON v.code = f.vendor JOIN departments d ON d.code = 'bridal-demo:gowns'
WHERE NOT EXISTS (SELECT 1 FROM items WHERE json_extract(data, '$.vendorItemName') = f.marker);
