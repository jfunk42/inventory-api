package com.jamesfunk.inventory;

import java.net.URI;

public final class Main {
  public static void main(String[] args) throws Exception {
    String token = required("INVENTORY_API_TOKEN");
    String mode = System.getenv().getOrDefault("DATABASE_MODE", "sqlite");
    Database database =
        switch (mode) {
          case "sqlite" ->
              new SqliteDatabase(
                  System.getenv().getOrDefault("SQLITE_URL", "jdbc:sqlite:inventory.db"));
          case "d1" ->
              new D1Database(
                  URI.create(
                      System.getenv().getOrDefault("D1_ENDPOINT", "http://inventory.d1/query")),
                  token);
          default -> throw new IllegalArgumentException("DATABASE_MODE must be sqlite or d1");
        };
    ApiServer server =
        new ApiServer(
            database, token, Integer.parseInt(System.getenv().getOrDefault("PORT", "8080")));
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  server.close();
                  try {
                    database.close();
                  } catch (Exception e) {
                    System.err.println("Database shutdown failed: " + e.getMessage());
                  }
                }));
    server.start();
    System.out.println("Inventory API listening on port " + server.port() + ApiServer.PREFIX + "/");
  }

  private static String required(String name) {
    String value = System.getenv(name);
    if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    return value;
  }
}
