package com.jamesfunk.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class InventoryService {
  private final Database database;
  private static final Set<String> SEARCH_FIELDS =
      Set.of("name", "description", "vendorItemName", "fabric", "trim");

  InventoryService(Database database) {
    this.database = database;
  }

  ObjectNode create(String resource, ObjectNode body) {
    Catalog.validate(resource, body, false);
    if (body.has("id") || body.has("version")) {
      throw new ApiException(400, "IDs and versions are generated on create");
    }
    ObjectNode data = body.deepCopy();
    String now = Instant.now().toString();
    data.put("createdDate", now).put("modifiedDate", now);
    if (resource.equals("items")) {
      if (!data.hasNonNull("quantityOnHand")) data.put("quantityOnHand", 0);
      if (!data.hasNonNull("reorderPoint")) data.put("reorderPoint", 0);
    }
    if (resource.equals("purchaseOrderItems")) {
      data.put("quantityReceived", 0);
    }
    if (resource.equals("itemTransferRequests") || resource.equals("receivingVouchers")) {
      if (!data.hasNonNull("status")) data.put("status", "pending");
    } else if (Catalog.contract(resource).path("fields").has("status")
        && !data.hasNonNull("status")) {
      data.put("status", "A");
    }
    return hydrate(
        database
            .query(
                "INSERT INTO " + resource + " (data) VALUES (?) RETURNING id, data, version",
                data.toString())
            .get(0));
  }

  ObjectNode read(String resource, long id) {
    Catalog.contract(resource);
    ArrayNode rows =
        database.query("SELECT id, data, version FROM " + resource + " WHERE id = ?", id);
    if (rows.isEmpty()) {
      throw new ApiException(404, "Record not found");
    }
    return hydrate(rows.get(0));
  }

  ObjectNode update(String resource, long id, ObjectNode body) {
    Catalog.validate(resource, body, false, false);
    if (!body.has("version")
        || !body.get("version").isIntegralNumber()
        || !body.get("version").canConvertToLong()
        || body.get("version").longValue() <= 0) {
      throw new ApiException(400, "A positive version is required for updates");
    }
    if (body.has("id")
        && (!body.get("id").isIntegralNumber() || body.get("id").longValue() != id)) {
      throw new ApiException(400, "Body ID must match path ID");
    }
    ObjectNode current = read(resource, id);
    long expected = body.get("version").longValue();
    if (current.path("version").longValue() != expected) {
      throw new ApiException(409, "Record was modified; read the latest version");
    }
    ObjectNode data = current.deepCopy();
    body.fields().forEachRemaining(entry -> data.set(entry.getKey(), entry.getValue()));
    data.remove(List.of("id", "version", "createdDate", "modifiedDate", "quantityReceived"));
    Catalog.validate(resource, data, false);
    data.put("createdDate", current.path("createdDate").asText());
    data.put("modifiedDate", Instant.now().toString());
    if (resource.equals("purchaseOrderItems")) {
      if (body.has("quantityReceived")) {
        throw new ApiException(400, "Receive stock through a receiving voucher");
      }
      data.set("quantityReceived", current.path("quantityReceived"));
    }
    ArrayNode result =
        database.query(
            "UPDATE "
                + resource
                + " SET data = ?, version = version + 1 WHERE id = ? AND version = ? RETURNING id, data, version",
            data.toString(),
            id,
            expected);
    if (result.isEmpty()) {
      throw new ApiException(409, "Record was modified; read the latest version");
    }
    return hydrate(result.get(0));
  }

  void delete(String resource, long id, long version) {
    Catalog.contract(resource);
    ArrayNode rows =
        database.query(
            "DELETE FROM " + resource + " WHERE id = ? AND version = ? RETURNING id", id, version);
    if (rows.isEmpty()) {
      read(resource, id);
      throw new ApiException(409, "Record was modified; read the latest version");
    }
  }

  JsonNode list(
      String resource,
      ObjectNode filter,
      Map<String, String> options,
      String extra,
      List<Object> extraParams) {
    JsonNode contract = Catalog.contract(resource);
    Catalog.validate(resource, filter, true);
    filter = filter.deepCopy();
    StringBuilder discoveryWhere = new StringBuilder(extra);
    List<Object> discoveryParams = new ArrayList<>(extraParams);
    if (options.containsKey("inStockOnly") && !resource.equals("items")) {
      throw new ApiException(400, "inStockOnly is only supported for items");
    }
    if (resource.equals("items")) {
      String inStock = options.get("inStockOnly");
      if (inStock != null && !Set.of("true", "false").contains(inStock)) {
        throw new ApiException(400, "inStockOnly must be true or false");
      }
      if ("true".equals(inStock)) discoveryWhere.append(" AND quantityOnHand > 0");
      JsonNode lower = filter.remove("priceMoreThan");
      JsonNode upper = filter.remove("priceLessThan");
      for (JsonNode bound : new JsonNode[] {lower, upper}) {
        if (bound != null && (bound.isNull() || !bound.canConvertToInt() || bound.intValue() < 0)) {
          throw new ApiException(400, "Price bounds must be non-negative 32-bit integers");
        }
      }
      if (lower != null && upper != null && lower.intValue() >= upper.intValue()) {
        throw new ApiException(400, "priceMoreThan must be less than priceLessThan");
      }
      String price =
          "coalesce(json_extract(data, '$.currentPrice'), json_extract(data, '$.salePrice'), json_extract(data, '$.regularPrice'))";
      if (lower != null) {
        discoveryWhere.append(" AND ").append(price).append(" > ?");
        discoveryParams.add(lower.intValue());
      }
      if (upper != null) {
        discoveryWhere.append(" AND ").append(price).append(" < ?");
        discoveryParams.add(upper.intValue());
      }
    }
    int page = integerOption(options, "page", 1, Integer.MAX_VALUE);
    int size = integerOption(options, "size", 500, 500);
    String sort = options.getOrDefault("sortField", "id");
    String direction =
        options.getOrDefault("sortDirection", "asc").toLowerCase(java.util.Locale.ROOT);
    if (!sort.matches("[A-Za-z][A-Za-z0-9]*")
        || !contract.path("fields").has(sort)
        || Set.of("array", "object").contains(contract.path("fields").path(sort).asText())) {
      throw new ApiException(400, "Invalid sortField");
    }
    if (!Set.of("asc", "desc").contains(direction)) {
      throw new ApiException(400, "sortDirection must be asc or desc");
    }
    StringBuilder where = new StringBuilder(" WHERE 1 = 1");
    List<Object> params = new ArrayList<>();
    filter
        .fields()
        .forEachRemaining(
            entry -> {
              String field = expression(entry.getKey());
              JsonNode value = entry.getValue();
              if (value.isNull()) {
                where.append(" AND ").append(field).append(" IS NULL");
              } else if (value.isTextual() && SEARCH_FIELDS.contains(entry.getKey())) {
                where.append(" AND instr(lower(").append(field).append("), lower(?)) > 0");
                params.add(value.asText());
              } else {
                where.append(" AND ").append(field).append(" = ?");
                params.add(sqlValue(value));
              }
            });
    where.append(discoveryWhere);
    params.addAll(discoveryParams);
    List<Object> pageParams = new ArrayList<>(params);
    pageParams.add(size);
    pageParams.add(((long) page - 1) * size);
    var results =
        database.batch(
            List.of(
                new Database.Query("SELECT count(*) AS total FROM " + resource + where, params),
                new Database.Query(
                    "SELECT id, data, version FROM "
                        + resource
                        + where
                        + " ORDER BY "
                        + expression(sort)
                        + " "
                        + direction
                        + (sort.equals("id") ? "" : ", id asc")
                        + " LIMIT ? OFFSET ?",
                    pageParams)));
    ArrayNode records = Json.MAPPER.createArrayNode();
    results.get(1).forEach(row -> records.add(hydrate(row)));
    if (contract.path("arrayList").asBoolean()) return records;
    ObjectNode envelope = Json.MAPPER.createObjectNode();
    envelope
        .put("page", page)
        .put("size", size)
        .put("sortField", sort)
        .put("sortDirection", direction)
        .put("total", results.get(0).get(0).path("total").longValue());
    envelope.set("result", records);
    return envelope;
  }

  JsonNode list(String resource, ObjectNode filter, Map<String, String> options) {
    return list(resource, filter, options, "", List.of());
  }

  ObjectNode duplicate(long id) {
    ObjectNode item = read("items", id);
    item.remove(
        List.of("id", "version", "createdDate", "modifiedDate", "itemNumber", "quantityReceived"));
    item.put("quantityOnHand", 0);
    return create("items", item);
  }

  ObjectNode complete(long id, ObjectNode body) {
    if (body.size() != 1 || !body.has("version")) {
      throw new ApiException(400, "Completion body must contain only version");
    }
    ObjectNode change = body.deepCopy().put("status", "completed");
    return update("receivingVouchers", id, change);
  }

  private static ObjectNode hydrate(JsonNode row) {
    ObjectNode data = Json.object(row.path("data").asText());
    return data.put("id", row.path("id").longValue())
        .put("version", row.path("version").longValue());
  }

  private static String expression(String field) {
    return field.equals("id") || field.equals("version")
        ? field
        : "json_extract(data, '$." + field + "')";
  }

  private static Object sqlValue(JsonNode value) {
    if (value.isBoolean()) return value.booleanValue() ? 1 : 0;
    if (value.isIntegralNumber()) return value.longValue();
    if (value.isNumber()) return value.doubleValue();
    return value.asText();
  }

  static int integerOption(Map<String, String> options, String key, int defaultValue, int maximum) {
    try {
      int value = Integer.parseInt(options.getOrDefault(key, String.valueOf(defaultValue)));
      if (value < 1 || value > maximum) throw new NumberFormatException();
      return value;
    } catch (NumberFormatException e) {
      throw new ApiException(400, key + " must be between 1 and " + maximum);
    }
  }
}
