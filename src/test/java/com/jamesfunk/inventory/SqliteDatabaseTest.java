package com.jamesfunk.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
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
}
