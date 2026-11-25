package com.jamesfunk.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

final class D1Database implements Database {
  private final URI endpoint;
  private final String token;
  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  D1Database(URI endpoint, String token) {
    this.endpoint = endpoint;
    this.token = token;
  }

  @Override
  public List<ArrayNode> batch(List<Query> queries) {
    ObjectNode body = Json.MAPPER.createObjectNode();
    ArrayNode batch = body.putArray("batch");
    for (Query query : queries) {
      ObjectNode entry = batch.addObject();
      entry.put("sql", query.sql());
      entry.set("params", Json.MAPPER.valueToTree(query.params()));
    }
    HttpRequest request =
        HttpRequest.newBuilder(endpoint)
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build();
    try {
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
      JsonNode envelope = Json.MAPPER.readTree(response.body());
      if (response.statusCode() != 200
          || envelope == null
          || !envelope.path("success").asBoolean()) {
        String error = envelope == null ? "" : envelope.path("errors").toString();
        if (error.contains("SQLITE_CONSTRAINT")
            || error.contains("inventory_conflict:")
            || error.contains("constraint failed")
            || error.contains("Completed vouchers")
            || error.contains("Approved transfers")
            || error.contains("Create a pending")
            || error.contains("Cannot complete")
            || error.contains("Receiving quantity")
            || error.contains("must match")
            || error.contains("does not match")) {
          throw new ApiException(409, "Database constraint rejected this operation");
        }
        System.err.println("D1 query failed: HTTP " + response.statusCode());
        throw new ApiException(503, "Cloudflare D1 is unavailable");
      }
      JsonNode result = envelope.path("result");
      if (!result.isArray() || result.size() != queries.size()) {
        throw new ApiException(503, "Invalid Cloudflare D1 response");
      }
      List<ArrayNode> results = new ArrayList<>();
      for (JsonNode entry : result) {
        if (!entry.path("success").asBoolean()
            || !(entry.get("results") instanceof ArrayNode rows)) {
          System.err.println("D1 returned a failed query result");
          throw new ApiException(503, "Cloudflare D1 query failed");
        }
        results.add(rows);
      }
      return results;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ApiException(503, "Cloudflare D1 request interrupted");
    } catch (IOException e) {
      System.err.println("D1 transport failure: " + e.getClass().getSimpleName());
      throw new ApiException(503, "Cloudflare D1 is unavailable");
    }
  }
}
