package com.jamesfunk.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ApiServer implements AutoCloseable {
  static final String PREFIX = "/inventory_api";
  private static final int MAX_BODY = 1024 * 1024;
  private final HttpServer server;
  private final ExecutorService executor = Executors.newFixedThreadPool(16);
  private final InventoryService service;
  private final SpecialOrders specialOrders;
  private final Database database;
  private final byte[] token;

  ApiServer(Database database, String token, int port) throws IOException {
    this(database, token, port, "0.0.0.0");
  }

  ApiServer(Database database, String token, int port, String host) throws IOException {
    if (token == null || token.length() < 24) {
      throw new IllegalArgumentException("INVENTORY_API_TOKEN must contain at least 24 characters");
    }
    this.token = token.getBytes(StandardCharsets.UTF_8);
    this.database = database;
    service = new InventoryService(database);
    specialOrders = new SpecialOrders(database);
    server = HttpServer.create(new InetSocketAddress(host, port), 128);
    server.setExecutor(executor);
    server.createContext("/", this::handle);
  }

  void start() {
    server.start();
  }

  int port() {
    return server.getAddress().getPort();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try {
      String path = exchange.getRequestURI().getPath();
      if (path.equals(PREFIX) || path.startsWith(PREFIX + "/")) {
        path = path.substring(PREFIX.length());
      }
      if (path.isEmpty()) path = "/";
      String method = exchange.getRequestMethod();
      exchange.getResponseHeaders().set("Cache-Control", "no-store");
      exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
      if (method.equals("GET") && path.equals("/")) {
        send(exchange, 200, "text/html; charset=utf-8", html());
        return;
      }
      if (method.equals("GET") && path.equals("/openapi.json")) {
        sendJson(exchange, 200, OpenApi.document());
        return;
      }
      if (method.equals("GET") && path.equals("/health")) {
        database.query("SELECT id FROM items LIMIT 1");
        sendJson(exchange, 200, Json.MAPPER.createObjectNode().put("status", "ok"));
        return;
      }
      authenticate(exchange);
      String[] parts = path.split("/");
      if (parts.length < 3 || !parts[1].equals("api")) {
        throw new ApiException(404, "Route not found");
      }
      String resource = parts[2];
      Map<String, String> options = queryOptions(exchange.getRequestURI().getRawQuery());
      if (resource.equals("posTransactions") && parts.length == 3 && method.equals("POST")) {
        sendJson(exchange, 201, specialOrders.addSample(body(exchange)));
        return;
      }
      if (resource.equals("posTransactions") && parts.length == 4 && method.equals("GET")) {
        sendJson(
            exchange,
            200,
            parts[3].equals("unissuedSpecialOrders")
                ? specialOrders.list(options)
                : specialOrders.read(positiveId(parts[3])));
        return;
      }
      if (resource.equals("purchaseOrders") && method.equals("POST")) {
        if (parts.length == 6 && parts[3].equals("createForTrxItems")) {
          sendJson(
              exchange,
              200,
              specialOrders.create(
                  jsonBody(exchange), positiveId(parts[4]), booleanOption(parts[5])));
          return;
        }
        if (parts.length == 8 && parts[4].equals("addTransactionItem")) {
          sendJson(
              exchange,
              200,
              specialOrders.associate(
                  positiveId(parts[3]),
                  positiveId(parts[5]),
                  positiveId(parts[6]),
                  booleanOption(parts[7]),
                  body(exchange)));
          return;
        }
      }
      Catalog.contract(resource);
      if (parts.length == 3) {
        switch (method) {
          case "POST" -> sendJson(exchange, 201, service.create(resource, body(exchange)));
          case "GET" ->
              sendJson(
                  exchange, 200, service.list(resource, Json.MAPPER.createObjectNode(), options));
          default -> throw new ApiException(405, "Use GET or POST on this collection");
        }
        return;
      }
      if (parts.length == 4 && parts[3].equals("list") && method.equals("POST")) {
        sendJson(exchange, 200, service.list(resource, body(exchange), options));
        return;
      }
      if (resource.equals("items") && method.equals("GET") && parts.length >= 6) {
        if (parts.length == 6 && parts[3].equals("duplicate")) {
          positiveId(parts[5]);
          sendJson(exchange, 201, service.duplicate(positiveId(parts[4])));
          return;
        }
        if (Set.of("onHand", "belowReorderPoint", "withoutPictures", "recentlyAdded")
            .contains(parts[3])) {
          sendJson(exchange, 200, itemReport(parts, options));
          return;
        }
      }
      if (resource.equals("receivingVouchers")
          && parts.length == 5
          && parts[4].equals("complete")
          && method.equals("PUT")) {
        sendJson(exchange, 200, service.complete(positiveId(parts[3]), body(exchange)));
        return;
      }
      if (parts.length != 4) {
        throw new ApiException(
            404, "Route not implemented; see openapi.json for supported operations");
      }
      long id = positiveId(parts[3]);
      switch (method) {
        case "GET" -> sendJson(exchange, 200, service.read(resource, id));
        case "PUT" -> sendJson(exchange, 200, service.update(resource, id, body(exchange)));
        case "DELETE" -> {
          service.delete(resource, id, positiveId(options.getOrDefault("version", "")));
          exchange.sendResponseHeaders(204, -1);
        }
        default -> throw new ApiException(405, "Use GET, PUT, or DELETE on this record");
      }
    } catch (ApiException e) {
      if (e.status == 401) exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
      sendJson(exchange, e.status, Json.MAPPER.createObjectNode().put("error", e.getMessage()));
    } catch (Exception e) {
      System.err.println(
          "API request failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
      sendJson(exchange, 500, Json.MAPPER.createObjectNode().put("error", "Internal server error"));
    } finally {
      exchange.close();
    }
  }

  private JsonNode itemReport(String[] parts, Map<String, String> options) {
    String report = parts[3];
    if (parts.length != (report.equals("recentlyAdded") ? 9 : 7)) {
      throw new ApiException(404, "Invalid report route");
    }
    ObjectNode filter = Json.MAPPER.createObjectNode();
    long department = nonNegativeId(parts[4]);
    long vendor = nonNegativeId(parts[5]);
    if (department != 0) filter.put("departmentId", department);
    if (vendor != 0) filter.put("vendorId", vendor);
    if (!parts[6].equalsIgnoreCase("all")) filter.put("status", parts[6]);
    String extra =
        switch (report) {
          case "onHand" -> " AND quantityOnHand > 0";
          case "belowReorderPoint" ->
              " AND quantityOnHand < coalesce(json_extract(data, '$.reorderPoint'), 0)";
          case "withoutPictures" ->
              " AND NOT EXISTS (SELECT 1 FROM itemPictures WHERE inventoryItemId = items.id)";
          default -> "";
        };
    List<Object> params = new ArrayList<>();
    if (report.equals("recentlyAdded")) {
      try {
        LocalDate start = LocalDate.parse(parts[7]);
        LocalDate end = LocalDate.parse(parts[8]);
        if (start.isAfter(end)) throw new DateTimeParseException("Date order", parts[7], 0);
        extra =
            " AND json_extract(data, '$.createdDate') >= ? AND json_extract(data, '$.createdDate') < ?";
        params.add(start.atStartOfDay().toInstant(ZoneOffset.UTC).toString());
        params.add(end.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC).toString());
      } catch (DateTimeParseException | ArithmeticException e) {
        throw new ApiException(400, "Use ordered YYYY-MM-DD startDate and endDate");
      }
    }
    return service.list("items", filter, options, extra, params);
  }

  private void authenticate(HttpExchange exchange) {
    String supplied = exchange.getRequestHeaders().getFirst("token");
    String authorization = exchange.getRequestHeaders().getFirst("Authorization");
    if (authorization != null && authorization.startsWith("Bearer ")) {
      supplied = authorization.substring(7);
    }
    if (supplied == null
        || !MessageDigest.isEqual(token, supplied.getBytes(StandardCharsets.UTF_8))) {
      throw new ApiException(401, "A valid token header or Bearer token is required");
    }
  }

  private static ObjectNode body(HttpExchange exchange) throws IOException {
    JsonNode data = jsonBody(exchange);
    if (!(data instanceof ObjectNode object))
      throw new ApiException(400, "Request body must be a JSON object");
    return object;
  }

  private static JsonNode jsonBody(HttpExchange exchange) throws IOException {
    byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
    if (bytes.length > MAX_BODY) throw new ApiException(413, "Request body exceeds 1 MiB");
    JsonNode data = Json.parse(new String(bytes, StandardCharsets.UTF_8));
    if (data == null || data.isMissingNode())
      throw new ApiException(400, "Request body must contain JSON");
    return data;
  }

  private static boolean booleanOption(String value) {
    if (!Set.of("true", "false").contains(value))
      throw new ApiException(400, "Expected true or false");
    return Boolean.parseBoolean(value);
  }

  private static Map<String, String> queryOptions(String query) {
    Map<String, String> result = new HashMap<>();
    if (query != null && !query.isEmpty()) {
      for (String pair : query.split("&")) {
        String[] parts = pair.split("=", 2);
        try {
          String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
          String value =
              parts.length == 2 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
          if (result.putIfAbsent(key, value) != null)
            throw new ApiException(400, "Duplicate query parameter: " + key);
        } catch (IllegalArgumentException e) {
          throw new ApiException(400, "Invalid query encoding");
        }
      }
    }
    return result;
  }

  private static long positiveId(String value) {
    long id = nonNegativeId(value);
    if (id == 0) throw new ApiException(400, "ID or version must be positive");
    return id;
  }

  private static long nonNegativeId(String value) {
    try {
      if (!value.matches("[0-9]+")) throw new NumberFormatException();
      long id = Long.parseLong(value);
      if (id < 0) throw new NumberFormatException();
      return id;
    } catch (NumberFormatException e) {
      throw new ApiException(400, "ID or version must be a non-negative integer");
    }
  }

  private static void sendJson(HttpExchange exchange, int status, JsonNode data)
      throws IOException {
    send(exchange, status, "application/json; charset=utf-8", data.toString());
  }

  private static void send(HttpExchange exchange, int status, String type, String data)
      throws IOException {
    byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", type);
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
  }

  private static String html() {
    return """
                <!doctype html>
                <html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width">
                <title>Inventory API</title>
                <style>body{font:18px system-ui;max-width:900px;margin:4rem auto;padding:1rem;line-height:1.6}
                pre{overflow:auto;background:#eee;padding:1rem}a{color:#0645ad}</style>
                <h1>Inventory API</h1><p>Java inventory CRUD backed by Cloudflare D1.
                A standalone API for inventory, purchasing, receiving, and stock transfers.</p>
                <p><a href="openapi.json">OpenAPI specification</a> &middot; <a href="health">Health</a></p>
                <p>Resources: items, vendors, departments, colorGroups, sizeGroups, sizes, itemPictures,
                itemItemAttributes, itemTransferRequests, purchaseOrders, purchaseOrderItems,
                receivingVouchers, receivingVoucherItems, companies, locations, contacts,
                itemInterests, itemAddOns, leadTimes.</p>
                <p>All data endpoints require your API token. Do not put credentials in URLs.</p>
                <pre>curl -H "token: $INVENTORY_API_TOKEN" \\
                  https://demo.jfunk42.com/inventory_api/api/items

                curl -X POST -H "token: $INVENTORY_API_TOKEN" \\
                  -H 'Content-Type: application/json' -d '{"name":"Sample gown","quantityOnHand":2}' \\
                  https://demo.jfunk42.com/inventory_api/api/items</pre>
                <p>List: POST /api/{resource}/list with a JSON filter and page/size/sortField/sortDirection
                query parameters. PUT merges supplied fields and requires the latest version.
                DELETE requires ?version=N. Referenced records cannot be deleted.</p>
                <p>Complete receiving with PUT /api/receivingVouchers/{id}/complete and {"version":N}.
                Approve a transfer by updating status to "approved". Both stock changes are atomic.
                Completed vouchers and approved transfers are immutable.</p>
                <p>Gown discovery: POST /api/items/list?inStockOnly=true with sample, size, color,
                retailerId, vendorId, departmentId, priceMoreThan and priceLessThan filters.
                Prices use exclusive bounds on currentPrice, falling back to salePrice then regularPrice.
                Sample stock is not a guarantee of try-on availability.</p>
                <p>Locations store addresses and paired latitude/longitude coordinates, with one location
                per company. Match item retailerId to company retailerId, then location companyId to
                company id. Data endpoints are private: keep the API token on your backend.</p>
                </html>
                """;
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }
}
