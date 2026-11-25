export interface Query {
  sql: string;
  params: (string | number | null)[];
}

function isParameter(value: unknown): value is string | number | null {
  return (
    value === null ||
    typeof value === "string" ||
    (typeof value === "number" && Number.isFinite(value))
  );
}

export function parseQueries(body: unknown): Query[] {
  if (
    typeof body !== "object" ||
    body === null ||
    !("batch" in body) ||
    !Array.isArray(body.batch) ||
    body.batch.length < 1 ||
    body.batch.length > 10
  ) {
    throw new Error("Expected 1 to 10 database queries");
  }
  return body.batch.map((query: unknown) => {
    if (
      typeof query !== "object" ||
      query === null ||
      !("sql" in query) ||
      typeof query.sql !== "string" ||
      !("params" in query) ||
      !Array.isArray(query.params) ||
      !query.params.every(isParameter)
    ) {
      throw new Error("Invalid parameterized database query");
    }
    return { sql: query.sql, params: query.params };
  });
}
