package com.jamesfunk.inventory;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ApiIntegrationTest {
  private static final String TOKEN = "integration-test-token-32-characters";
  private SqliteDatabase database;
  private ApiServer server;
  private final HttpClient client = HttpClient.newHttpClient();

  @BeforeEach
  void start() throws Exception {
    database = new SqliteDatabase("jdbc:sqlite::memory:");
    server = new ApiServer(database, TOKEN, 0);
    server.start();
  }

  @AfterEach
  void stop() throws Exception {
    server.close();
    database.close();
  }

  record Reply(int status, JsonNode json) {}

  private Reply request(String method, String path, String body, boolean auth) throws Exception {
    var builder =
        HttpRequest.newBuilder(
            URI.create("http://localhost:" + server.port() + ApiServer.PREFIX + path));
    if (auth) builder.header("token", TOKEN);
    builder.header("Content-Type", "application/json");
    builder.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body));
    var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    return new Reply(
        response.statusCode(),
        response.body().isBlank()
                || !response
                    .headers()
                    .firstValue("Content-Type")
                    .orElse("")
                    .startsWith("application/json")
            ? null
            : Json.parse(response.body()));
  }

  private Reply request(String method, String path, String body) throws Exception {
    return request(method, path, body, true);
  }

  private ObjectNode create(String resource, String body) throws Exception {
    Reply reply = request("POST", "/api/" + resource, body);
    assertEquals(201, reply.status, () -> String.valueOf(reply.json));
    return (ObjectNode) reply.json;
  }

  private ObjectNode read(String resource, long id) throws Exception {
    Reply reply = request("GET", "/api/" + resource + "/" + id, null);
    assertEquals(200, reply.status);
    return (ObjectNode) reply.json;
  }

  private long id(String resource, String body) throws Exception {
    return create(resource, body).path("id").longValue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "items",
        "vendors",
        "departments",
        "colorGroups",
        "sizeGroups",
        "sizes",
        "itemPictures",
        "itemItemAttributes",
        "itemTransferRequests",
        "purchaseOrders",
        "purchaseOrderItems",
        "receivingVouchers",
        "receivingVoucherItems"
      })
  void everyResourceSupportsCrudAndVersionConflicts(String resource) throws Exception {
    long vendor = id("vendors", "{\"name\":\"Vendor\",\"code\":\"V1\"}");
    long group = id("sizeGroups", "{\"name\":\"Sizes\"}");
    long item = id("items", "{\"name\":\"Gown\",\"quantityOnHand\":5}");
    long other = id("items", "{\"name\":\"Other\"}");
    long po = id("purchaseOrders", "{\"vendorId\":" + vendor + "}");
    long voucher = id("receivingVouchers", "{\"vendorId\":" + vendor + "}");
    String body =
        switch (resource) {
          case "vendors", "departments" -> "{\"name\":\"New\",\"code\":\"N2\"}";
          case "colorGroups", "sizeGroups", "items" -> "{\"name\":\"New\"}";
          case "sizes" -> "{\"size\":\"12\",\"groupId\":" + group + "}";
          case "itemPictures" ->
              "{\"imageUrl\":\"https://example.com/gown.jpg\",\"inventoryItemId\":" + item + "}";
          case "itemItemAttributes" -> "{\"attributeId\":1,\"itemId\":" + item + "}";
          case "itemTransferRequests" ->
              "{\"fromItemId\":" + item + ",\"toItemId\":" + other + ",\"quantity\":1}";
          case "purchaseOrders", "receivingVouchers" -> "{\"vendorId\":" + vendor + "}";
          case "purchaseOrderItems" ->
              "{\"quantity\":1,\"purchaseOrderId\":" + po + ",\"inventoryItemId\":" + item + "}";
          case "receivingVoucherItems" ->
              "{\"quantity\":1,\"receivingVoucherId\":"
                  + voucher
                  + ",\"inventoryItemId\":"
                  + item
                  + "}";
          default -> throw new AssertionError(resource);
        };
    ObjectNode created = create(resource, body);
    long record = created.path("id").longValue();
    assertEquals(1, created.path("version").longValue());
    assertEquals(created, read(resource, record));
    Reply listed = request("POST", "/api/" + resource + "/list", "{\"id\":" + record + "}");
    assertEquals(200, listed.status);
    JsonNode rows = listed.json.isArray() ? listed.json : listed.json.path("result");
    assertEquals(1, rows.size());
    Reply updated = request("PUT", "/api/" + resource + "/" + record, "{\"version\":1}");
    assertEquals(200, updated.status, () -> String.valueOf(updated.json));
    assertEquals(2, updated.json.path("version").longValue());
    assertEquals(409, request("PUT", "/api/" + resource + "/" + record, "{\"version\":1}").status);
    assertEquals(
        409, request("DELETE", "/api/" + resource + "/" + record + "?version=1", null).status);
    assertEquals(
        204, request("DELETE", "/api/" + resource + "/" + record + "?version=2", null).status);
    assertEquals(404, request("GET", "/api/" + resource + "/" + record, null).status);
  }

  @Test
  void authenticationAndInputValidationFailClosed() throws Exception {
    assertEquals(401, request("GET", "/api/items", null, false).status);
    assertEquals(200, request("GET", "/health", null, false).status);
    Reply spec = request("GET", "/openapi.json", null, false);
    assertEquals(200, spec.status);
    assertEquals("3.0.3", spec.json.path("openapi").asText());
    for (String body :
        new String[] {
          "[]",
          "not json",
          "{} {}",
          "{\"name\":\"Gown\",\"quantityOnHand\":-1}",
          "{\"name\":\"Gown\",\"quantityOnHand\":\"2\"}",
          "{\"name\":\"Gown\",\"unknown\":1}",
          "{\"name\":\"Gown\",\"id\":1}",
          "{\"name\":\"Gown\",\"createdDate\":\"forged\"}",
          "{}"
        }) {
      assertEquals(400, request("POST", "/api/items", body).status, body);
    }
    long item = id("items", "{\"name\":\"Gown\"}");
    assertEquals(400, request("PUT", "/api/items/" + item, "{\"name\":\"Changed\"}").status);
    assertEquals(
        400,
        request("PUT", "/api/items/" + item, "{\"version\":1,\"createdDate\":\"forged\"}").status);
    assertEquals(400, request("DELETE", "/api/items/" + item, null).status);
    assertEquals(
        409, request("POST", "/api/items", "{\"name\":\"Bad reference\",\"vendorId\":999}").status);
  }

  @Test
  void paginationSearchReportsAndSortingAreBoundedAndParameterized() throws Exception {
    id("items", "{\"name\":\"Alpha gown\",\"quantityOnHand\":1,\"reorderPoint\":3,\"cost\":29.95}");
    id("items", "{\"name\":\"Beta gown\",\"quantityOnHand\":0,\"reorderPoint\":1}");
    Reply listed =
        request(
            "POST",
            "/api/items/list?page=2&size=1&sortField=name&sortDirection=asc",
            "{\"name\":\"GOWN\"}");
    assertEquals(200, listed.status);
    assertEquals(2, listed.json.path("total").intValue());
    assertEquals("Beta gown", listed.json.path("result").get(0).path("name").asText());
    assertEquals(
        1, request("POST", "/api/items/list", "{\"cost\":29.95}").json.path("total").intValue());
    assertEquals(
        0,
        request("POST", "/api/items/list", "{\"name\":\"' OR 1=1 --\"}")
            .json
            .path("total")
            .intValue());
    for (String query :
        new String[] {
          "size=501", "page=0", "sortField=id%20DESC--", "sortDirection=bad", "size=1&size=2"
        }) {
      assertEquals(400, request("GET", "/api/items?" + query, null).status, query);
    }
    assertEquals(
        1, request("GET", "/api/items/onHand/0/0/all", null).json.path("total").intValue());
    assertEquals(
        2,
        request("GET", "/api/items/belowReorderPoint/0/0/all", null).json.path("total").intValue());
    assertEquals(
        2,
        request("GET", "/api/items/withoutPictures/0/0/all", null).json.path("total").intValue());
    String date = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
    assertEquals(
        2,
        request("GET", "/api/items/recentlyAdded/0/0/all/" + date + "/" + date, null)
            .json
            .path("total")
            .intValue());
  }

  @Test
  void referencesPreventOrphaning() throws Exception {
    long vendor = id("vendors", "{\"name\":\"Vendor\",\"code\":\"V1\"}");
    id("items", "{\"name\":\"Gown\",\"vendorId\":" + vendor + "}");
    assertEquals(409, request("DELETE", "/api/vendors/" + vendor + "?version=1", null).status);
    assertEquals(200, request("GET", "/api/vendors/" + vendor, null).status);
  }

  @Test
  void receivingCompletesAtomicallyExactlyOnceAndLocksItsLines() throws Exception {
    long vendor = id("vendors", "{\"name\":\"Vendor\",\"code\":\"V1\"}");
    long item = id("items", "{\"name\":\"Gown\",\"quantityOnHand\":2}");
    long po = id("purchaseOrders", "{\"vendorId\":" + vendor + "}");
    long poLine =
        id(
            "purchaseOrderItems",
            "{\"purchaseOrderId\":" + po + ",\"inventoryItemId\":" + item + ",\"quantity\":5}");
    long voucher = id("receivingVouchers", "{\"vendorId\":" + vendor + "}");
    String lineBody =
        "{\"receivingVoucherId\":"
            + voucher
            + ",\"inventoryItemId\":"
            + item
            + ",\"purchaseOrderItemId\":"
            + poLine
            + ",\"quantity\":2}";
    long line = id("receivingVoucherItems", lineBody);
    id("receivingVoucherItems", lineBody);
    Reply complete =
        request("PUT", "/api/receivingVouchers/" + voucher + "/complete", "{\"version\":1}");
    assertEquals(200, complete.status, () -> String.valueOf(complete.json));
    assertEquals(6, read("items", item).path("quantityOnHand").intValue());
    assertEquals(4, read("purchaseOrderItems", poLine).path("quantityReceived").intValue());
    long differentItem = id("items", "{\"name\":\"Different item\"}");
    assertEquals(
        409,
        request(
                "PUT",
                "/api/purchaseOrderItems/" + poLine,
                "{\"version\":2,\"inventoryItemId\":" + differentItem + "}")
            .status);
    assertEquals(
        409,
        request("PUT", "/api/receivingVouchers/" + voucher + "/complete", "{\"version\":2}")
            .status);
    assertEquals(
        409,
        request("PUT", "/api/receivingVoucherItems/" + line, "{\"version\":1,\"quantity\":1}")
            .status);
    assertEquals(
        409, request("DELETE", "/api/receivingVoucherItems/" + line + "?version=1", null).status);
    assertEquals(409, request("POST", "/api/receivingVoucherItems", lineBody).status);
    assertEquals(6, read("items", item).path("quantityOnHand").intValue());
  }

  @Test
  void overReceivingAndEmptyVoucherCompletionRollBack() throws Exception {
    long vendor = id("vendors", "{\"name\":\"Vendor\",\"code\":\"V1\"}");
    long item = id("items", "{\"name\":\"Gown\"}");
    long po = id("purchaseOrders", "{\"vendorId\":" + vendor + "}");
    long poLine =
        id(
            "purchaseOrderItems",
            "{\"purchaseOrderId\":" + po + ",\"inventoryItemId\":" + item + ",\"quantity\":1}");
    long voucher = id("receivingVouchers", "{\"vendorId\":" + vendor + "}");
    assertEquals(
        409,
        request("PUT", "/api/receivingVouchers/" + voucher + "/complete", "{\"version\":1}")
            .status);
    id(
        "receivingVoucherItems",
        "{\"receivingVoucherId\":"
            + voucher
            + ",\"inventoryItemId\":"
            + item
            + ",\"purchaseOrderItemId\":"
            + poLine
            + ",\"quantity\":2}");
    assertEquals(
        409,
        request("PUT", "/api/receivingVouchers/" + voucher + "/complete", "{\"version\":1}")
            .status);
    assertEquals(0, read("items", item).path("quantityOnHand").intValue());
    assertEquals(1, read("receivingVouchers", voucher).path("version").intValue());
    assertEquals(0, read("purchaseOrderItems", poLine).path("quantityReceived").intValue());
  }

  @Test
  void transferMovesStockAtomicallyAndInsufficientStockRollsBack() throws Exception {
    long source = id("items", "{\"name\":\"Source\",\"quantityOnHand\":3}");
    long destination = id("items", "{\"name\":\"Destination\"}");
    long transfer =
        id(
            "itemTransferRequests",
            "{\"fromItemId\":" + source + ",\"toItemId\":" + destination + ",\"quantity\":2}");
    assertEquals(
        200,
        request(
                "PUT",
                "/api/itemTransferRequests/" + transfer,
                "{\"version\":1,\"status\":\"approved\"}")
            .status);
    assertEquals(1, read("items", source).path("quantityOnHand").intValue());
    assertEquals(2, read("items", destination).path("quantityOnHand").intValue());
    assertEquals(
        409,
        request("DELETE", "/api/itemTransferRequests/" + transfer + "?version=2", null).status);
    long excessive =
        id(
            "itemTransferRequests",
            "{\"fromItemId\":" + source + ",\"toItemId\":" + destination + ",\"quantity\":2}");
    assertEquals(
        409,
        request(
                "PUT",
                "/api/itemTransferRequests/" + excessive,
                "{\"version\":1,\"status\":\"approved\"}")
            .status);
    assertEquals(1, read("items", source).path("quantityOnHand").intValue());
    assertEquals(2, read("items", destination).path("quantityOnHand").intValue());
    assertEquals("pending", read("itemTransferRequests", excessive).path("status").asText());
  }

  @Test
  void concurrentUpdatesCannotLoseStockChanges() throws Exception {
    long item = id("items", "{\"name\":\"Gown\"}");
    var changes =
        java.util.stream.IntStream.range(1, 3)
            .mapToObj(
                quantity ->
                    CompletableFuture.supplyAsync(
                        () -> {
                          try {
                            return request(
                                    "PUT",
                                    "/api/items/" + item,
                                    "{\"version\":1,\"quantityOnHand\":" + quantity + "}")
                                .status;
                          } catch (Exception e) {
                            throw new RuntimeException(e);
                          }
                        }))
            .toList();
    var statuses = changes.stream().map(CompletableFuture::join).sorted().toList();
    assertEquals(java.util.List.of(200, 409), statuses);
    assertEquals(2, read("items", item).path("version").intValue());
  }
}
