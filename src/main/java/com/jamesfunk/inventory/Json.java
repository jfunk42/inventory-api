package com.jamesfunk.inventory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;

final class Json {
  static final ObjectMapper MAPPER =
      new ObjectMapper()
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  static JsonNode parse(String value) {
    try {
      return MAPPER.readTree(value);
    } catch (JsonProcessingException e) {
      throw new ApiException(400, "Invalid JSON");
    }
  }

  static ObjectNode object(String value) {
    JsonNode node = parse(value);
    if (!(node instanceof ObjectNode object)) {
      throw new ApiException(400, "Request body must be a JSON object");
    }
    return object;
  }

  static JsonNode resource(String name) {
    try (InputStream stream = Json.class.getResourceAsStream("/" + name)) {
      if (stream == null) {
        throw new IllegalStateException("Missing resource: " + name);
      }
      return MAPPER.readTree(stream);
    } catch (IOException e) {
      throw new IllegalStateException("Cannot read resource: " + name, e);
    }
  }
}
