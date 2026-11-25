package com.jamesfunk.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

final class Catalog {
  static final JsonNode CONTRACTS = Json.resource("contracts.json");
  private static final Set<String> MANAGED =
      Set.of(
          "lineItems",
          "sizes",
          "sizeGroups",
          "colorGroups",
          "vendor",
          "additionalImages",
          "attributes");
  private static final Set<String> READ_ONLY =
      Set.of("id", "version", "createdDate", "modifiedDate", "quantityReceived");
  private static final Set<String> NON_NEGATIVE =
      Set.of(
          "quantityOnHand",
          "quantityInStock",
          "quantity",
          "quantityReceived",
          "reorderPoint",
          "cost",
          "orderCost",
          "regularPrice",
          "salePrice",
          "currentPrice",
          "upchargePrice",
          "upchargeCost",
          "inventoryCost",
          "retailFactor");

  static JsonNode contract(String resource) {
    JsonNode contract = CONTRACTS.get(resource);
    if (contract == null) {
      throw new ApiException(404, "Unknown inventory resource");
    }
    return contract;
  }

  static void validate(String resource, ObjectNode body, boolean filter) {
    validate(resource, body, filter, !filter);
  }

  static void validate(String resource, ObjectNode body, boolean filter, boolean requireFields) {
    JsonNode contract = contract(resource);
    Iterator<Map.Entry<String, JsonNode>> fields = body.fields();
    while (fields.hasNext()) {
      var entry = fields.next();
      String key = entry.getKey();
      JsonNode value = entry.getValue();
      JsonNode type = contract.path("fields").get(key);
      if (type == null) {
        throw new ApiException(400, "Unknown field: " + key);
      }
      if (!filter && MANAGED.contains(key)) {
        throw new ApiException(400, "Use the related resource endpoints for " + key);
      }
      if (!filter && READ_ONLY.contains(key) && !key.equals("id") && !key.equals("version")) {
        throw new ApiException(400, "Read-only field: " + key);
      }
      if (value.isNull()) {
        continue;
      }
      boolean valid =
          switch (type.asText()) {
            case "integer" -> value.isIntegralNumber() && value.canConvertToLong();
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "string" -> value.isTextual() && value.textValue().length() <= 10000;
            case "array" -> value.isArray();
            case "object" -> value.isObject();
            default -> false;
          };
      if (!valid) {
        throw new ApiException(400, "Invalid type for " + key + ": expected " + type.asText());
      }
      if (filter && value.isContainerNode()) {
        throw new ApiException(400, "Only scalar fields can be filtered");
      }
      if (!filter && NON_NEGATIVE.contains(key) && value.decimalValue().signum() < 0) {
        throw new ApiException(400, key + " cannot be negative");
      }
    }
    if (requireFields) {
      for (JsonNode required : contract.path("required")) {
        JsonNode value = body.get(required.asText());
        if (value == null || value.isNull() || (value.isTextual() && value.asText().isBlank())) {
          throw new ApiException(400, "Required field: " + required.asText());
        }
        if (value.isIntegralNumber() && value.longValue() <= 0) {
          throw new ApiException(400, required.asText() + " must be positive");
        }
      }
    }
  }
}
