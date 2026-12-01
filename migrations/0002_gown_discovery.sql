CREATE TABLE IF NOT EXISTS companies (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  retailerId TEXT GENERATED ALWAYS AS (json_extract(data, '$.retailerId')) STORED NOT NULL UNIQUE
);
CREATE TABLE IF NOT EXISTS locations (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  companyId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.companyId')) STORED NOT NULL UNIQUE REFERENCES companies(id),
  latitude REAL GENERATED ALWAYS AS (json_extract(data, '$.latitude')) STORED CHECK(latitude BETWEEN -90 AND 90),
  longitude REAL GENERATED ALWAYS AS (json_extract(data, '$.longitude')) STORED CHECK(longitude BETWEEN -180 AND 180),
  CHECK((latitude IS NULL) = (longitude IS NULL))
);
CREATE TABLE IF NOT EXISTS contacts (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1
);
CREATE TABLE IF NOT EXISTS itemInterests (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  contactId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.contactId')) STORED NOT NULL REFERENCES contacts(id),
  itemId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.itemId')) STORED NOT NULL REFERENCES items(id),
  departmentId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.departmentId')) STORED REFERENCES departments(id)
);
CREATE INDEX IF NOT EXISTS interests_contact ON itemInterests(contactId);
CREATE INDEX IF NOT EXISTS interests_item ON itemInterests(itemId);
CREATE TABLE IF NOT EXISTS itemAddOns (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  itemId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.itemId')) STORED NOT NULL REFERENCES items(id),
  vendorId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.vendorId')) STORED REFERENCES vendors(id)
);
CREATE INDEX IF NOT EXISTS addons_item ON itemAddOns(itemId);
CREATE TABLE IF NOT EXISTS leadTimes (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  data TEXT NOT NULL CHECK(json_valid(data)),
  version INTEGER NOT NULL DEFAULT 1,
  itemId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.itemId')) STORED REFERENCES items(id),
  vendorId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.vendorId')) STORED REFERENCES vendors(id),
  departmentId INTEGER GENERATED ALWAYS AS (json_extract(data, '$.departmentId')) STORED REFERENCES departments(id)
);
CREATE INDEX IF NOT EXISTS leadtimes_item ON leadTimes(itemId);
CREATE INDEX IF NOT EXISTS items_retailer ON items(json_extract(data, '$.retailerId'));
