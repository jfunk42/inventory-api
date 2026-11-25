package com.jamesfunk.inventory;

import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;

interface Database extends AutoCloseable {
  record Query(String sql, List<Object> params) {
    Query(String sql, Object... params) {
      this(sql, java.util.Arrays.asList(params));
    }
  }

  List<ArrayNode> batch(List<Query> queries);

  default ArrayNode query(String sql, Object... params) {
    return batch(List.of(new Query(sql, params))).get(0);
  }

  @Override
  default void close() throws Exception {}
}
