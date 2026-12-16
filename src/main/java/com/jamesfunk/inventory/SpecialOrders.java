package com.jamesfunk.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SpecialOrders {
  static final String RETAILER = "bridal-demo:purchasing";
  static final long EMPLOYEE = 1;
  private static final String ELIGIBLE =
      "t.retailerId = ? AND json_extract(t.data, '$.typeDescription') = 'Special Order'"
          + " AND coalesce(json_extract(t.data, '$.cancel'), 0) = 0";
  private final Database db;

  SpecialOrders(Database db) {
    this.db = db;
  }

  ObjectNode list(Map<String, String> options) {
    int page = integer(options.getOrDefault("page", "1"), 100_000);
    int size = integer(options.getOrDefault("size", "500"), 500);
    String sort = options.getOrDefault("sortField", "id");
    String direction = options.getOrDefault("sortDirection", "asc");
    if (!sort.equals("id") || !Set.of("asc", "desc").contains(direction)) {
      throw new ApiException(400, "Sort by id in ascending or descending order");
    }
    var params = new ArrayList<Object>();
    params.add(RETAILER);
    var where = new StringBuilder(ELIGIBLE);
    for (String key : List.of("eventDateStart", "eventDateEnd")) {
      if (options.containsKey(key)) {
        try {
          params.add(Instant.parse(options.get(key)).toString());
        } catch (DateTimeParseException e) {
          throw new ApiException(400, "Use ISO date-times for the event date range");
        }
        where.append(
            key.equals("eventDateStart")
                ? " AND julianday(json_extract(t.data, '$.eventDate')) >= julianday(?)"
                : " AND julianday(json_extract(t.data, '$.eventDate')) <= julianday(?)");
      }
    }
    if (options.containsKey("eventContactId")) {
      params.add(integer(options.get("eventContactId"), Integer.MAX_VALUE));
      where.append(" AND json_extract(t.data, '$.eventContactId') = ?");
    }
    where.append(
        " AND EXISTS (SELECT 1 FROM posTransactionItems l JOIN items i ON i.id = l.inventoryItemId"
            + " WHERE l.transactionId = t.id AND l.purchaseOrderItemId IS NULL AND i.vendorId IS NOT NULL");
    for (String key : List.of("departmentId", "vendorId")) {
      if (options.containsKey(key)) {
        params.add(integer(options.get(key), Integer.MAX_VALUE));
        where.append(key.equals("vendorId") ? " AND i.vendorId = ?" : " AND i.departmentId = ?");
      }
    }
    where.append(")");
    var pageParams = new ArrayList<>(params);
    pageParams.add(size);
    pageParams.add((long) (page - 1) * size);
    var results =
        db.batch(
            List.of(
                new Database.Query(
                    "SELECT count(*) AS total FROM posTransactions t WHERE " + where, params),
                new Database.Query(
                    "SELECT t.* FROM posTransactions t WHERE "
                        + where
                        + " ORDER BY t.id "
                        + direction
                        + " LIMIT ? OFFSET ?",
                    pageParams)));
    var rows = Json.MAPPER.createArrayNode();
    for (JsonNode row : results.get(1)) rows.add(order(row));
    return Json.MAPPER
        .createObjectNode()
        .put("page", page)
        .put("size", size)
        .put("sortField", sort)
        .put("sortDirection", direction)
        .put("total", results.get(0).get(0).path("total").asLong())
        .set("result", rows);
  }

  ObjectNode read(long id) {
    var rows =
        db.query(
            "SELECT t.* FROM posTransactions t WHERE " + ELIGIBLE + " AND t.id = ?", RETAILER, id);
    if (rows.isEmpty()) throw new ApiException(404, "Special order not found");
    return order(rows.get(0));
  }

  private ObjectNode order(JsonNode row) {
    ObjectNode result = hydrate(row);
    ArrayNode lines = result.putArray("lineItems");
    for (JsonNode line :
        db.query(
            """
        SELECT l.*, p.purchaseOrderId, i.vendorId, i.departmentId, i.data AS itemData,
          json_extract(v.data, '$.name') AS vendorName,
          json_extract(d.data, '$.name') AS departmentName
        FROM posTransactionItems l JOIN items i ON i.id = l.inventoryItemId
        JOIN vendors v ON v.id = i.vendorId LEFT JOIN departments d ON d.id = i.departmentId
        LEFT JOIN purchaseOrderItems p ON p.id = l.purchaseOrderItemId
        WHERE l.transactionId = ? ORDER BY l.id
        """,
            result.path("id").asLong())) {
      ObjectNode item = hydrate(line);
      item.put("itemVendorId", line.path("vendorId").asLong());
      item.put("itemDepartmentId", line.path("departmentId").asLong());
      item.put("vendorName", line.path("vendorName").asText(""));
      item.set("purchaseOrderId", line.path("purchaseOrderId"));
      item.set("purchaseOrderItemId", line.path("purchaseOrderItemId"));
      ObjectNode inventory = Json.object(line.path("itemData").asText());
      inventory.put("departmentName", line.path("departmentName").asText(""));
      item.set("inventoryItem", inventory);
      lines.add(item);
    }
    return result;
  }

  ArrayNode create(JsonNode selection, long employee, boolean copyNotes) {
    checkEmployee(employee, copyNotes);
    if (!selection.isArray() || selection.isEmpty() || selection.size() > 100) {
      throw new ApiException(400, "Select 1 to 100 order lines for one purchase order");
    }
    var ids = new HashSet<Long>();
    var lines = new ArrayList<JsonNode>();
    for (JsonNode input : selection) {
      JsonNode line = selected(input);
      if (!ids.add(line.path("id").asLong())) throw new ApiException(400, "Duplicate order line");
      lines.add(line);
    }
    long vendor = lines.get(0).path("vendorId").asLong();
    if (lines.stream().anyMatch(line -> line.path("vendorId").asLong() != vendor)) {
      throw new ApiException(400, "A purchase order can only contain one vendor");
    }
    String now = Instant.now().toString();
    ObjectNode header =
        Json.MAPPER
            .createObjectNode()
            .put("vendorId", vendor)
            .put("retailerId", RETAILER)
            .put("employeeId", employee)
            .put("status", "pending")
            .put("orderDate", now)
            .put("createdDate", now)
            .put("modifiedDate", now);
    var queries = new ArrayList<Database.Query>();
    queries.add(
        new Database.Query(
            """
        INSERT INTO purchaseOrders(data)
        SELECT json_set(?, '$.purchaseOrderNumber', coalesce(max(purchaseOrderNumber), 0) + 1)
        FROM purchaseOrders
        """,
            header.toString()));
    var payload = Json.MAPPER.createArrayNode();
    for (JsonNode line : lines) payload.add(lineData(line, now));
    queries.add(
        new Database.Query(
            """
        INSERT INTO purchaseOrderItems(data)
        SELECT json_set(line.value, '$.purchaseOrderId', (
          SELECT id FROM purchaseOrders ORDER BY purchaseOrderNumber DESC LIMIT 1))
        FROM json_each(?) line
        """,
            payload.toString()));
    db.batch(queries);
    ArrayNode result = Json.MAPPER.createArrayNode();
    for (JsonNode line : lines) result.add(confirmed(line));
    return result;
  }

  ObjectNode associate(long poId, long contact, long employee, boolean copyNotes, JsonNode input) {
    checkEmployee(employee, copyNotes);
    JsonNode line = selected(input);
    if (line.path("contactId").asLong() != contact)
      throw new ApiException(400, "Order contact does not match");
    ObjectNode body = lineData(line, Instant.now().toString()).put("purchaseOrderId", poId);
    db.query("INSERT INTO purchaseOrderItems(data) VALUES (?)", body.toString());
    return confirmed(line);
  }

  private ObjectNode confirmed(JsonNode source) {
    for (JsonNode line : read(source.path("transactionId").asLong()).path("lineItems")) {
      if (line.path("id").asLong() == source.path("id").asLong()) return (ObjectNode) line;
    }
    throw new IllegalStateException("Linked order line is missing");
  }

  private JsonNode selected(JsonNode input) {
    JsonNode id = input.path("id");
    if (!input.isObject() || !id.isIntegralNumber() || !id.canConvertToLong() || id.asLong() < 1) {
      throw new ApiException(400, "Supply an order line ID");
    }
    var rows =
        db.query(
            """
        SELECT l.*, i.vendorId, json_extract(t.data, '$.contactId') AS contactId
        FROM posTransactionItems l JOIN posTransactions t ON t.id = l.transactionId
        JOIN items i ON i.id = l.inventoryItemId
        WHERE l.id = ? AND l.purchaseOrderItemId IS NULL AND i.vendorId IS NOT NULL AND
        """
                + ELIGIBLE,
            id.asLong(),
            RETAILER);
    if (rows.isEmpty()) throw new ApiException(409, "Order line is no longer eligible");
    return rows.get(0);
  }

  private static ObjectNode lineData(JsonNode line, String now) {
    return Json.MAPPER
        .createObjectNode()
        .put("transactionId", line.path("transactionId").asLong())
        .put("transactionItemId", line.path("id").asLong())
        .put("inventoryItemId", line.path("inventoryItemId").asLong())
        .put("quantity", line.path("quantity").asLong())
        .put("quantityReceived", 0)
        .put("retailerId", RETAILER)
        .put("createdDate", now)
        .put("modifiedDate", now);
  }

  private static ObjectNode hydrate(JsonNode row) {
    return Json.object(row.path("data").asText())
        .put("id", row.path("id").asLong())
        .put("version", row.path("version").asLong());
  }

  private static void checkEmployee(long employee, boolean copyNotes) {
    if (employee != EMPLOYEE || copyNotes)
      throw new ApiException(403, "Use the demo purchasing employee without copying notes");
  }

  private static int integer(String value, int max) {
    try {
      int number = Integer.parseInt(value);
      if (number > 0 && number <= max) return number;
    } catch (NumberFormatException ignored) {
      // Report the same error for invalid and out-of-range pagination.
    }
    throw new ApiException(400, "Invalid list option");
  }
}
