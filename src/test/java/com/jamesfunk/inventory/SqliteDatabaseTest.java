package com.jamesfunk.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteDatabaseTest {
  @TempDir Path directory;

  @Test
  void inventorySurvivesDatabaseAndApplicationRestart() throws Exception {
    String url = "jdbc:sqlite:" + directory.resolve("inventory.db");
    long id;
    try (var database = new SqliteDatabase(url)) {
      var service = new InventoryService(database);
      id =
          service
              .create("items", Json.object("{\"name\":\"Persistent gown\",\"quantityOnHand\":4}"))
              .path("id")
              .longValue();
    }
    try (var database = new SqliteDatabase(url)) {
      var service = new InventoryService(database);
      var item = service.read("items", id);
      assertEquals("Persistent gown", item.path("name").asText());
      assertEquals(4, item.path("quantityOnHand").intValue());
      assertEquals(1, item.path("version").intValue());
    }
  }

  @Test
  void existingInventoryUpgradesAndGownRecordsSurviveRestart() throws Exception {
    String url = "jdbc:sqlite:" + directory.resolve("upgrade.db");
    try (var connection = DriverManager.getConnection(url);
        var stream = getClass().getResourceAsStream("/migrations/0001_inventory.sql");
        var statement = connection.createStatement()) {
      statement.executeUpdate(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
      statement.executeUpdate(
          "INSERT INTO items(data) VALUES ('{\"name\":\"Existing gown\",\"quantityOnHand\":3}')");
    }
    long location;
    long interest;
    try (var database = new SqliteDatabase(url)) {
      var service = new InventoryService(database);
      assertEquals(3, service.read("items", 1).path("quantityOnHand").intValue());
      long company =
          service
              .create(
                  "companies", Json.object("{\"name\":\"Showroom\",\"retailerId\":\"store-01\"}"))
              .path("id")
              .longValue();
      location =
          service
              .create(
                  "locations",
                  Json.object(
                      "{\"companyId\":"
                          + company
                          + ",\"name\":\"Main\",\"address1\":\"1 Main St\",\"city\":\"Denver\",\"country\":\"US\","
                          + "\"latitude\":39.7,\"longitude\":-104.9}"))
              .path("id")
              .longValue();
      long contact =
          service.create("contacts", Json.object("{\"typeId\":1}")).path("id").longValue();
      interest =
          service
              .create(
                  "itemInterests",
                  Json.object("{\"contactId\":" + contact + ",\"itemId\":1,\"triedOn\":true}"))
              .path("id")
              .longValue();
      ApiException error =
          assertThrows(
              ApiException.class,
              () ->
                  database.query(
                      "UPDATE locations SET data = json_set(data, '$.latitude', 91) WHERE id = ?",
                      location));
      assertEquals(409, error.status);
    }
    try (var database = new SqliteDatabase(url)) {
      var service = new InventoryService(database);
      assertEquals(39.7, service.read("locations", location).path("latitude").doubleValue());
      assertEquals(true, service.read("itemInterests", interest).path("triedOn").asBoolean());
      assertEquals(3, service.read("items", 1).path("quantityOnHand").intValue());
    }
  }
}
