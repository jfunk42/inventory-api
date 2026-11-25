export const PREFIX = "/inventory_api";

export function route(path: string): "redirect" | "public" | "api" | "missing" {
  if (path === PREFIX) return "redirect";
  if (
    path === `${PREFIX}/` ||
    path === `${PREFIX}/health` ||
    path === `${PREFIX}/openapi.json`
  ) {
    return "public";
  }
  if (path.startsWith(`${PREFIX}/api/`)) return "api";
  return "missing";
}

export async function authorized(
  headers: Headers,
  expected: string | undefined,
): Promise<boolean> {
  if (!expected || expected.length < 24) return false;
  const authorization = headers.get("Authorization");
  const supplied = authorization?.startsWith("Bearer ")
    ? authorization.slice(7)
    : headers.get("token");
  if (supplied === null || supplied === undefined) return false;
  const encoder = new TextEncoder();
  const hashes = await Promise.all(
    [supplied, expected].map((value) =>
      crypto.subtle.digest("SHA-256", encoder.encode(value)),
    ),
  );
  const a = new Uint8Array(hashes[0]);
  const b = new Uint8Array(hashes[1]);
  let difference = 0;
  for (let i = 0; i < a.length; i++) difference |= a[i] ^ b[i];
  return difference === 0;
}
