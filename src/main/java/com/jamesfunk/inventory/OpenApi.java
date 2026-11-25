package com.jamesfunk.inventory;

import com.fasterxml.jackson.databind.JsonNode;

final class OpenApi {
  private static final JsonNode DOCUMENT = Json.resource("openapi.json");

  static JsonNode document() {
    return DOCUMENT;
  }
}
