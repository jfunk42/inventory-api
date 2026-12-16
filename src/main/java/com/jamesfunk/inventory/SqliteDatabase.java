package com.jamesfunk.inventory;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

final class SqliteDatabase implements Database {
  private final Connection connection;

  SqliteDatabase(String url) throws Exception {
    connection = DriverManager.getConnection(url);
    try (var statement = connection.createStatement()) {
      statement.execute("PRAGMA foreign_keys = ON");
      statement.execute("PRAGMA busy_timeout = 5000");
    }
    for (String file :
        List.of("0001_inventory.sql", "0002_gown_discovery.sql", "0003_special_orders.sql")) {
      applyScript(file);
    }
  }

  void applyScript(String file) throws Exception {
    try (var stream = getClass().getResourceAsStream("/migrations/" + file)) {
      if (stream == null) {
        throw new IllegalStateException("Missing database migration: " + file);
      }
      String migration = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      try (var statement = connection.createStatement()) {
        statement.executeUpdate(migration);
      }
    }
  }

  @Override
  public synchronized List<ArrayNode> batch(List<Query> queries) {
    try {
      connection.setAutoCommit(false);
      List<ArrayNode> results = new ArrayList<>();
      for (Query query : queries) {
        try (var statement = connection.prepareStatement(query.sql())) {
          for (int i = 0; i < query.params().size(); i++) {
            statement.setObject(i + 1, query.params().get(i));
          }
          ArrayNode rows = Json.MAPPER.createArrayNode();
          if (statement.execute()) {
            try (var rs = statement.getResultSet()) {
              int count = rs.getMetaData().getColumnCount();
              while (rs.next()) {
                ObjectNode row = rows.addObject();
                for (int i = 1; i <= count; i++) {
                  row.set(
                      rs.getMetaData().getColumnLabel(i), Json.MAPPER.valueToTree(rs.getObject(i)));
                }
              }
            }
          }
          results.add(rows);
        }
      }
      connection.commit();
      return results;
    } catch (SQLException e) {
      try {
        connection.rollback();
      } catch (SQLException rollback) {
        e.addSuppressed(rollback);
      }
      if (e.getErrorCode() == 19) {
        throw new ApiException(409, "Database constraint: " + e.getMessage());
      }
      throw new IllegalStateException("Database operation failed", e);
    } finally {
      try {
        connection.setAutoCommit(true);
      } catch (SQLException e) {
        throw new IllegalStateException("Cannot restore database connection", e);
      }
    }
  }

  @Override
  public void close() throws SQLException {
    connection.close();
  }
}
