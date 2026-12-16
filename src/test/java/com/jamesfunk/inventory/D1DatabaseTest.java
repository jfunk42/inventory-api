package com.jamesfunk.inventory;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class D1DatabaseTest {
  @Test
  void d1AdapterSendsBoundQueriesAndSupportsCrudAndAtomicReceiving() throws Exception {
    String token = "integration-test-token-32-characters";
    try (var sqlite = new SqliteDatabase("jdbc:sqlite::memory:")) {
      HttpServer gateway = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      gateway.createContext(
          "/query",
          exchange -> {
            assertEquals("Bearer " + token, exchange.getRequestHeaders().getFirst("Authorization"));
            var body =
                Json.parse(
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            List<Database.Query> queries = new ArrayList<>();
            body.path("batch")
                .forEach(
                    query -> {
                      List<Object> params = new ArrayList<>();
                      query
                          .path("params")
                          .forEach(
                              param ->
                                  params.add(
                                      param.isIntegralNumber()
                                          ? param.longValue()
                                          : param.asText()));
                      queries.add(new Database.Query(query.path("sql").asText(), params));
                    });
            var envelope = Json.MAPPER.createObjectNode();
            envelope.put("success", true).putArray("errors");
            ArrayNode result = envelope.putArray("result");
            sqlite
                .batch(queries)
                .forEach(rows -> result.addObject().put("success", true).set("results", rows));
            byte[] bytes = envelope.toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
          });
      gateway.start();
      try {
        Database d1 =
            new D1Database(
                URI.create("http://localhost:" + gateway.getAddress().getPort() + "/query"), token);
        var service = new InventoryService(d1);
        var item = service.create("items", Json.object("{\"name\":\"Gown\",\"quantityOnHand\":2}"));
        var vendor = service.create("vendors", Json.object("{\"name\":\"Vendor\",\"code\":\"V\"}"));
        var voucher =
            service.create(
                "receivingVouchers",
                Json.object("{\"vendorId\":" + vendor.path("id").longValue() + "}"));
        service.create(
            "receivingVoucherItems",
            Json.object(
                "{\"receivingVoucherId\":"
                    + voucher.path("id").longValue()
                    + ",\"inventoryItemId\":"
                    + item.path("id").longValue()
                    + ",\"quantity\":3}"));
        service.complete(voucher.path("id").longValue(), Json.object("{\"version\":1}"));
        assertEquals(
            5,
            service.read("items", item.path("id").longValue()).path("quantityOnHand").intValue());
        assertEquals(
            1,
            service.list("items", Json.object("{}"), java.util.Map.of()).path("total").intValue());
        sqlite.applyScript("demo_special_orders.sql");
        var specialOrders = new SpecialOrders(d1);
        var links = specialOrders.create(Json.parse("[{\"id\":910001},{\"id\":910002}]"), 1, false);
        assertEquals(links.get(0).path("purchaseOrderId"), links.get(1).path("purchaseOrderId"));
        assertEquals(2, specialOrders.list(java.util.Map.of()).path("total").intValue());
        sqlite.applyScript("demo_builder_gowns.sql");
        var sample = specialOrders.addSample(Json.object(ApiIntegrationTest.SAMPLE_ORDER));
        assertEquals(2, sample.path("lineItems").size());
        assertEquals(3, specialOrders.list(java.util.Map.of()).path("total").intValue());
      } finally {
        gateway.stop(0);
      }
    }
  }

  @Test
  void d1FailureIsNeverReturnedAsEmptySuccess() throws Exception {
    for (String response :
        List.of(
            "{\"success\":false,\"errors\":[{\"message\":\"unavailable\"}]}",
            "{\"success\":true,\"result\":[]}",
            "{\"success\":true,\"result\":[{\"success\":false,\"results\":[]}]}",
            "not-json")) {
      HttpServer gateway = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      gateway.createContext(
          "/",
          exchange -> {
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
          });
      gateway.start();
      try {
        var database =
            new D1Database(
                URI.create("http://localhost:" + gateway.getAddress().getPort()), "test");
        assertEquals(
            503, assertThrows(ApiException.class, () -> database.query("SELECT 1")).status);
      } finally {
        gateway.stop(0);
      }
    }
  }
}
