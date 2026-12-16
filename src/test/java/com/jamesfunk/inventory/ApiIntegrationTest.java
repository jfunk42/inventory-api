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
  static final String SAMPLE_ORDER =
      """
      {"retailerId":"bridal-demo:purchasing","typeDescription":"Special Order",
        "contactId":2,"employeeId":2,"percentPaid":25,
        "orderDate":"2026-01-15T00:00:00Z","eventDate":"2027-06-20T00:00:00Z",
        "lineItems":[
          {"itemVendorItemName":"bridal-demo:builder-1","quantity":1,"itemSize":"10"},
          {"itemVendorItemName":"bridal-demo:builder-2","quantity":2,"itemSize":"12"}
        ]}
      """;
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

  @Test
  void sampleOrderCreationUsesOnlyProvisionedGownsAndFictionalPeople() throws Exception {
    database.applyScript("demo_special_orders.sql");
    String path = "/api/posTransactions";
    assertEquals(401, request("POST", path, SAMPLE_ORDER, false).status());
    assertEquals(
        403,
        request(
                "POST",
                path,
                SAMPLE_ORDER.replace("bridal-demo:purchasing", "other-retailer"),
                true)
            .status());
    assertEquals(503, request("POST", path, SAMPLE_ORDER, true).status());
    database.applyScript("demo_builder_gowns.sql");
    database.applyScript("demo_builder_gowns.sql");
    assertEquals(
        400,
        request("POST", path, SAMPLE_ORDER.replace("bridal-demo:builder-2", "ordinary-gown"), true)
            .status());
    assertEquals(
        400,
        request("POST", path, SAMPLE_ORDER.replace("2027-06-20", "2025-06-20"), true).status());
    assertEquals(
        2,
        request("GET", path + "/unissuedSpecialOrders", null, true).json().path("total").asInt());
    var made = request("POST", path, SAMPLE_ORDER, true);
    assertEquals(201, made.status(), made.json().toString());
    var order = made.json();
    assertEquals("Sample Contact B", order.path("contactName").asText());
    assertEquals("Morgan Reed", order.path("employeeName").asText());
    assertEquals(6300, order.path("totalAmount").asInt());
    assertEquals(4725, order.path("balanceDue").asInt());
    assertEquals(
        "Garden Lace", order.path("lineItems").get(0).path("inventoryItem").path("name").asText());
    assertEquals("12", order.path("lineItems").get(1).path("itemSize").asText());
    assertEquals(
        3,
        request("GET", path + "/unissuedSpecialOrders", null, true).json().path("total").asInt());
    long lineId = order.path("lineItems").get(1).path("id").asLong();
    assertEquals(
        200,
        request(
                "POST",
                "/api/purchaseOrders/createForTrxItems/1/false",
                "[{\"id\":" + lineId + "}]",
                true)
            .status());
    assertEquals(
        12,
        database
            .query("SELECT sum(quantityOnHand) AS stock FROM items")
            .get(0)
            .path("stock")
            .asInt());
  }

  @Test
  void specialOrderPurchasingLinksAtomicallyAndKeepsPartialOrdersInTheFeed() throws Exception {
    database.applyScript("demo_special_orders.sql");
    database.applyScript("demo_special_orders.sql");
    String feed = "/api/posTransactions/unissuedSpecialOrders";
    String create = "/api/purchaseOrders/createForTrxItems/1/false";
    assertEquals(401, request("GET", feed, null, false).status());
    assertEquals(
        2, request("GET", feed + "?size=1&page=2", null, true).json().path("total").asInt());
    assertEquals(
        900002,
        request("GET", feed + "?size=1&page=2", null, true)
            .json()
            .path("result")
            .get(0)
            .path("id")
            .asInt());
    assertEquals(
        1, request("GET", feed + "?eventContactId=2", null, true).json().path("total").asInt());
    assertEquals(400, request("POST", create, "[{\"id\":910001},{\"id\":910003}]", true).status());
    var grouped = request("POST", create, "[{\"id\":910001},{\"id\":910002}]", true);
    assertEquals(200, grouped.status(), grouped.json().toString());
    assertEquals(
        grouped.json().get(0).path("purchaseOrderId"),
        grouped.json().get(1).path("purchaseOrderId"));
    assertEquals(2, request("GET", feed, null, true).json().path("total").asInt());
    assertEquals(409, request("POST", create, "[{\"id\":910001}]", true).status());
    long po = grouped.json().get(0).path("purchaseOrderId").asLong();
    String associate = "/api/purchaseOrders/" + po + "/addTransactionItem/";
    assertEquals(409, request("POST", associate + "1/1/false", "{\"id\":910003}", true).status());
    assertEquals(400, request("POST", associate + "1/1/false", "{\"id\":910004}", true).status());
    assertEquals(200, request("POST", associate + "2/1/false", "{\"id\":910004}", true).status());
    assertEquals(1, request("GET", feed, null, true).json().path("total").asInt());
    assertEquals(200, request("POST", create, "[{\"id\":910003}]", true).status());
    assertEquals(0, request("GET", feed, null, true).json().path("total").asInt());
    assertEquals(
        0,
        database
            .query("SELECT count(*) AS count FROM items WHERE quantityOnHand != 4")
            .get(0)
            .path("count")
            .asInt());
    assertEquals(
        3,
        database
            .query("SELECT count(*) AS count FROM purchaseOrders")
            .get(0)
            .path("count")
            .asInt());
    assertEquals(
        4,
        database
            .query("SELECT count(*) AS count FROM purchaseOrderItems")
            .get(0)
            .path("count")
            .asInt());
  }

  @Test
  void concurrentCreationCannotLeaveAnOrphanHeaderOrDuplicateOrderLink() throws Exception {
    database.applyScript("demo_special_orders.sql");
    String create = "/api/purchaseOrders/createForTrxItems/1/false";
    var first = CompletableFuture.supplyAsync(() -> createSamplePo(create));
    var second = CompletableFuture.supplyAsync(() -> createSamplePo(create));
    assertEquals(
        java.util.List.of(200, 409),
        java.util.stream.Stream.of(first.join(), second.join()).sorted().toList());
    assertEquals(
        2,
        database
            .query("SELECT count(*) AS count FROM purchaseOrders")
            .get(0)
            .path("count")
            .asInt());
    assertEquals(
        1,
        database
            .query("SELECT count(*) AS count FROM purchaseOrderItems")
            .get(0)
            .path("count")
            .asInt());
  }

  private int createSamplePo(String path) {
    try {
      return request("POST", path, "[{\"id\":910001}]", true).status();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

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

  @Test
  void gownDescriptorsPersistAndCombineWithExistingSearchFilters() throws Exception {
    ObjectNode gown =
        create(
            "items",
            "{\"name\":\"Luna\",\"description\":\"Botanical gown\",\"color\":\"Ivory\","
                + "\"fabric\":\"Silk satin\",\"trim\":\"Pearl beading\",\"sample\":true,"
                + "\"quantityOnHand\":2}");
    create("items", "{\"name\":\"Other\",\"fabric\":\"Tulle\",\"trim\":\"Pearl beading\"}");
    Reply found =
        request(
            "POST",
            "/api/items/list?inStockOnly=true",
            "{\"description\":\"botanical\",\"fabric\":\"SATIN\",\"trim\":\"pearl\","
                + "\"color\":\"Ivory\",\"sample\":true}");
    assertEquals(200, found.status);
    assertEquals(1, found.json.path("total").intValue());
    assertEquals(gown.path("id"), found.json.path("result").get(0).path("id"));
    Reply updated =
        request(
            "PUT",
            "/api/items/" + gown.path("id").longValue(),
            "{\"version\":1,\"fabric\":\"Crepe\",\"trim\":\"\"}");
    assertEquals(200, updated.status);
    assertEquals("Crepe", read("items", gown.path("id").longValue()).path("fabric").asText());
    assertEquals(400, request("POST", "/api/items", "{\"name\":\"Invalid\",\"fabric\":42}").status);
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
        "receivingVoucherItems",
        "companies",
        "locations",
        "contacts",
        "itemInterests",
        "itemAddOns",
        "leadTimes"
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
          case "companies" -> "{\"name\":\"Showroom\",\"retailerId\":\"showroom-1\"}";
          case "locations" ->
              "{\"companyId\":"
                  + id("companies", "{\"name\":\"Showroom\",\"retailerId\":\"showroom-1\"}")
                  + ",\"name\":\"Main\",\"address1\":\"1 Main St\",\"city\":\"Denver\",\"country\":\"US\","
                  + "\"latitude\":39.7392,\"longitude\":-104.9903}";
          case "contacts" ->
              "{\"typeId\":1,\"firstName\":\"Bride\",\"eventType\":\"WEDDING\",\"eventDate\":\"2027-06-01T00:00:00Z\"}";
          case "itemInterests" ->
              "{\"contactId\":"
                  + id("contacts", "{\"typeId\":1}")
                  + ",\"itemId\":"
                  + item
                  + ",\"triedOn\":false,\"notes\":\"Shortlisted\"}";
          case "itemAddOns" ->
              "{\"itemId\":"
                  + item
                  + ",\"addOnId\":1,\"description\":\"Sleeves\",\"upchargePrice\":125.5}";
          case "leadTimes" ->
              "{\"name\":\"Standard\",\"itemId\":"
                  + item
                  + ",\"vendorId\":"
                  + vendor
                  + ",\"wholesaleLeadTime\":16,\"customerPadding\":4,\"calculatedDeliveryDate\":\"2027-04-01T00:00:00Z\"}";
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
  void showroomLocationsValidateCoordinatesAndProtectReferences() throws Exception {
    long company = id("companies", "{\"name\":\"Showroom\",\"retailerId\":\"store-01\"}");
    String address =
        "{\"companyId\":"
            + company
            + ",\"name\":\"Denver\",\"address1\":\"1 Main St\",\"city\":\"Denver\",\"country\":\"US\"";
    for (String coordinates :
        new String[] {
          ",\"latitude\":91,\"longitude\":0}",
          ",\"latitude\":0,\"longitude\":-181}",
          ",\"latitude\":39.7}",
          ",\"longitude\":null,\"latitude\":0}",
          ",\"latitude\":\"39.7\",\"longitude\":-104.9}"
        }) {
      assertEquals(400, request("POST", "/api/locations", address + coordinates).status);
    }
    long location = id("locations", address + ",\"latitude\":90,\"longitude\":-180}");
    assertEquals(409, request("DELETE", "/api/companies/" + company + "?version=1", null).status);
    assertEquals(
        409,
        request("POST", "/api/companies", "{\"name\":\"Duplicate\",\"retailerId\":\"store-01\"}")
            .status);
    assertEquals(409, request("POST", "/api/locations", address + "}").status);
    assertEquals(
        409,
        request("PUT", "/api/locations/" + location, "{\"version\":1,\"companyId\":999}").status);
    assertEquals(
        400,
        request("PUT", "/api/locations/" + location, "{\"version\":1,\"latitude\":null}").status);
    Reply moved = request("PUT", "/api/locations/" + location, "{\"version\":1,\"latitude\":-90}");
    assertEquals(200, moved.status);
    assertEquals(-180, moved.json.path("longitude").intValue());
    assertEquals(
        200,
        request(
                "PUT",
                "/api/locations/" + location,
                "{\"version\":2,\"latitude\":null,\"longitude\":null}")
            .status);
    assertEquals(
        1,
        request("POST", "/api/locations/list", "{\"companyId\":" + company + "}")
            .json
            .path("total")
            .intValue());
  }

  @Test
  void bridalRecordsValidateUpstreamTypesAndForeignKeys() throws Exception {
    for (String body :
        new String[] {
          "{}",
          "{\"typeId\":2147483648}",
          "{\"typeId\":1,\"eventType\":\"BRIDAL\"}",
          "{\"typeId\":1,\"eventDate\":\"2027-06-01\"}",
          "{\"typeId\":1,\"eventDate\":\"not-a-date\"}",
          "{\"typeId\":1,\"paymentProfileMaskedAcctNumber\":\"1234\"}"
        }) {
      assertEquals(400, request("POST", "/api/contacts", body).status, body);
    }
    assertEquals(
        400, request("POST", "/api/companies", "{\"name\":\"Store\",\"retailerId\":1}").status);
    long contact = id("contacts", "{\"typeId\":1,\"eventType\":\"WEDDING\"}");
    long item = id("items", "{\"name\":\"Gown\",\"sample\":true}");
    assertEquals(
        409,
        request("POST", "/api/itemInterests", "{\"contactId\":999,\"itemId\":" + item + "}")
            .status);
    assertEquals(409, request("POST", "/api/itemAddOns", "{\"itemId\":999,\"addOnId\":1}").status);
    assertEquals(
        409, request("POST", "/api/leadTimes", "{\"name\":\"Invalid\",\"vendorId\":999}").status);
    assertEquals(
        400,
        request("POST", "/api/leadTimes", "{\"name\":\"Invalid\",\"wholesaleLeadTime\":-1}")
            .status);
    assertEquals(
        400,
        request(
                "POST",
                "/api/itemInterests",
                "{\"contactId\":" + contact + ",\"itemId\":" + item + ",\"retailerIds\":[123]}")
            .status);
    long interest =
        id(
            "itemInterests",
            "{\"contactId\":"
                + contact
                + ",\"itemId\":"
                + item
                + ",\"triedOn\":false,\"retailerIds\":[\"store-01\"]}");
    assertEquals(
        200,
        request("PUT", "/api/itemInterests/" + interest, "{\"version\":1,\"triedOn\":true}")
            .status);
    assertTrue(read("itemInterests", interest).path("triedOn").asBoolean());
    assertEquals(
        1,
        request("POST", "/api/itemInterests/list", "{\"contactId\":" + contact + "}").json.size());
    assertEquals(409, request("DELETE", "/api/contacts/" + contact + "?version=1", null).status);
    assertEquals(409, request("DELETE", "/api/items/" + item + "?version=1", null).status);
    assertEquals(
        409,
        request("PUT", "/api/itemInterests/" + interest, "{\"version\":2,\"itemId\":999}").status);
    assertEquals(item, read("itemInterests", interest).path("itemId").longValue());
  }

  @Test
  void gownDiscoveryCombinesPriceStockSampleAndRetailerFilters() throws Exception {
    String common =
        "\"sample\":true,\"size\":\"12\",\"color\":\"Ivory\",\"retailerId\":\"store-01\"";
    long gown =
        id(
            "items",
            "{\"name\":\"Gown\","
                + common
                + ",\"quantityOnHand\":1,\"regularPrice\":2000,\"salePrice\":1400.5}");
    id(
        "items",
        "{\"name\":\"Boundary\"," + common + ",\"quantityOnHand\":1,\"currentPrice\":1500}");
    id("items", "{\"name\":\"No stock\"," + common + ",\"currentPrice\":1400}");
    id("items", "{\"name\":\"No price\"," + common + ",\"quantityOnHand\":1}");
    id(
        "items",
        "{\"name\":\"Not a sample\",\"sample\":false,\"quantityOnHand\":1,\"currentPrice\":1400}");
    id(
        "items",
        "{\"name\":\"Other store\",\"sample\":true,\"quantityOnHand\":1,\"currentPrice\":1400,\"retailerId\":\"store-02\"}");
    String filter = "{" + common + ",\"priceMoreThan\":1300,\"priceLessThan\":1500}";
    Reply found = request("POST", "/api/items/list?inStockOnly=true", filter);
    assertEquals(200, found.status);
    assertEquals(1, found.json.path("total").intValue());
    assertEquals(gown, found.json.path("result").get(0).path("id").longValue());
    assertEquals(
        2,
        request("POST", "/api/items/list?inStockOnly=false", filter).json.path("total").intValue());
    assertEquals(
        5, request("GET", "/api/items?inStockOnly=true", null).json.path("total").intValue());
    assertEquals(
        0,
        request("POST", "/api/items/list", "{\"priceLessThan\":0}").json.path("total").intValue());
    for (String invalid :
        new String[] {
          "{\"priceMoreThan\":1500,\"priceLessThan\":1500}",
          "{\"priceMoreThan\":1600,\"priceLessThan\":1500}",
          "{\"priceLessThan\":-1}",
          "{\"priceMoreThan\":null}",
          "{\"priceLessThan\":2147483648}",
          "{\"priceLessThan\":1500.5}",
          "{\"priceMoreThan\":\"0 OR 1=1\"}"
        }) {
      assertEquals(400, request("POST", "/api/items/list", invalid).status, invalid);
    }
    assertEquals(400, request("POST", "/api/items/list?inStockOnly=yes", "{}").status);
    assertEquals(400, request("GET", "/api/contacts?inStockOnly=true", null).status);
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
