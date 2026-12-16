package com.jamesfunk.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class SpecialOrders {
  static final String RETAILER = "bridal-demo:purchasing";
  static final long EMPLOYEE = 1;
  private static final List<String> SAMPLE_CONTACTS =
      List.of("Sample Contact A", "Sample Contact B", "Sample Contact C", "Sample Contact D");
  private static final List<String> SAMPLE_ASSOCIATES =
      List.of("Avery Quinn", "Morgan Reed", "Riley Chen", "Jordan Ellis");
  private static final String BUILDER_ITEM_PREFIX = "bridal-demo:builder-";
  private static final String BUILDER_USER = "demo-order-builder";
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

  ObjectNode addSample(ObjectNode input) {
    if (!RETAILER.equals(input.path("retailerId").asText())
        || !"Special Order".equals(input.path("typeDescription").asText())) {
      throw new ApiException(403, "Only fictional demo special orders may be created");
    }
    if (input.size() != 8)
      throw new ApiException(400, "Supply only the supported demo special-order fields");
    int contact = sampleNumber(input, "contactId", 1, SAMPLE_CONTACTS.size());
    int associate = sampleNumber(input, "employeeId", 1, SAMPLE_ASSOCIATES.size());
    int paid = sampleNumber(input, "percentPaid", 0, 100);
    Instant orderDate = sampleDate(input, "orderDate");
    Instant eventDate = sampleDate(input, "eventDate");
    if (eventDate.isBefore(orderDate))
      throw new ApiException(400, "Event date must be on or after the order date");
    JsonNode lines = input.path("lineItems");
    if (!lines.isArray() || lines.isEmpty() || lines.size() > 12)
      throw new ApiException(400, "Supply 1 to 12 sample order lines");

    var markers = Json.MAPPER.createArrayNode();
    for (JsonNode line : lines) {
      JsonNode marker = line.path("itemVendorItemName");
      JsonNode size = line.path("itemSize");
      if (!line.isObject()
          || line.size() != 3
          || !marker.isTextual()
          || !marker.textValue().matches(BUILDER_ITEM_PREFIX + "[0-4]")
          || !size.isTextual()
          || !size.textValue().matches("[2468]|1[02468]|20")) {
        throw new ApiException(400, "Use only preset gowns and sizes");
      }
      sampleNumber(line, "quantity", 1, 10);
      markers.add(marker.textValue());
    }
    var gowns = new HashMap<String, JsonNode>();
    for (JsonNode gown :
        db.query(
            """
            SELECT i.id, json_extract(i.data, '$.vendorItemName') AS marker,
              json_extract(i.data, '$.color') AS color, json_extract(i.data, '$.currentPrice') AS price
            FROM items i JOIN vendors v ON i.vendorId = v.id
            WHERE json_extract(i.data, '$.retailerId') = ?
              AND json_extract(i.data, '$.vendorItemName') IN (SELECT value FROM json_each(?))
              AND v.code IN ('bridal-demo:atelier', 'bridal-demo:veil')
            """,
            RETAILER,
            markers.toString())) {
      if (gowns.putIfAbsent(gown.path("marker").asText(), gown) != null) {
        throw new ApiException(503, "Demo gowns are ambiguous; no order was created");
      }
    }
    var payload = Json.MAPPER.createArrayNode();
    int total = 0;
    for (JsonNode line : lines) {
      String marker = line.path("itemVendorItemName").textValue();
      JsonNode gown = gowns.get(marker);
      if (gown == null
          || !gown.path("price").isIntegralNumber()
          || gown.path("price").asLong() < 1
          || gown.path("price").asLong() > 10000
          || !gown.path("color").isTextual()) {
        throw new ApiException(503, "Demo gowns are not provisioned; no order was created");
      }
      int quantity = line.path("quantity").intValue();
      total += gown.path("price").intValue() * quantity;
      payload
          .addObject()
          .put("marker", marker)
          .put("inventoryItemId", gown.path("id").asLong())
          .put("quantity", quantity)
          .put("itemSize", line.path("itemSize").textValue())
          .put("itemColor", gown.path("color").textValue());
    }
    String key = UUID.randomUUID().toString();
    String contactName = SAMPLE_CONTACTS.get(contact - 1);
    ObjectNode header =
        Json.MAPPER
            .createObjectNode()
            .put("_builderId", key)
            .put("retailerId", RETAILER)
            .put("typeDescription", "Special Order")
            .put("orderDate", orderDate.toString())
            .put("eventDate", eventDate.toString())
            .put("contactId", contact)
            .put("eventContactId", contact)
            .put("contactName", contactName)
            .put("eventContactName", contactName + " Event")
            .put("employeeName", SAMPLE_ASSOCIATES.get(associate - 1))
            .put("createdByUser", BUILDER_USER)
            .put("totalAmount", total)
            .put("balanceDue", BigDecimal.valueOf((long) total * (100 - paid), 2))
            .put("percentPaid", paid);
    var result =
        db.batch(
            List.of(
                new Database.Query(
                    """
            INSERT INTO posTransactions(data)
            SELECT json_set(?, '$.trxNumber', coalesce(max(json_extract(data, '$.trxNumber')), 100) + 1)
            FROM posTransactions WHERE retailerId = ?
            HAVING count(CASE WHEN json_extract(data, '$.createdByUser') = ? THEN 1 END) < 500
            """,
                    header.toString(),
                    RETAILER,
                    BUILDER_USER),
                new Database.Query(
                    """
            INSERT INTO posTransactionItems(data)
            SELECT json_object('transactionId', t.id, 'inventoryItemId', (
                SELECT i.id FROM items i WHERE i.id = json_extract(line.value, '$.inventoryItemId')
                  AND json_extract(i.data, '$.retailerId') = t.retailerId
                  AND json_extract(i.data, '$.vendorItemName') = json_extract(line.value, '$.marker')),
              'itemSize', json_extract(line.value, '$.itemSize'),
              'itemColor', json_extract(line.value, '$.itemColor'),
              'quantity', json_extract(line.value, '$.quantity'))
            FROM posTransactions t, json_each(?) line
            WHERE t.retailerId = ? AND json_extract(t.data, '$._builderId') = ?
            ORDER BY CAST(line.key AS INTEGER)
            """,
                    payload.toString(),
                    RETAILER,
                    key),
                new Database.Query(
                    "SELECT * FROM posTransactions WHERE retailerId = ? AND json_extract(data, '$._builderId') = ?",
                    RETAILER,
                    key)));
    if (result.get(2).isEmpty())
      throw new ApiException(409, "The demo order limit has been reached");
    return order(result.get(2).get(0));
  }

  private static int sampleNumber(JsonNode input, String field, int min, int max) {
    JsonNode value = input.path(field);
    if (value.isIntegralNumber()
        && value.canConvertToInt()
        && value.intValue() >= min
        && value.intValue() <= max) return value.intValue();
    throw new ApiException(400, "Invalid demo " + field);
  }

  private static Instant sampleDate(JsonNode input, String field) {
    try {
      String value = input.path(field).asText();
      if (value.matches("\\d{4}-\\d{2}-\\d{2}T00:00:00Z")) return Instant.parse(value);
    } catch (DateTimeParseException e) {
      throw new ApiException(400, "Invalid demo " + field);
    }
    throw new ApiException(400, "Invalid demo " + field);
  }

  private ObjectNode order(JsonNode row) {
    ObjectNode result = hydrate(row);
    result.remove("_builderId");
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
