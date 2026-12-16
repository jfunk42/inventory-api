import { DurableObject, WorkerEntrypoint } from "cloudflare:workers";
import { authorized, route } from "./http";
import { parseQueries } from "./queries";

interface Env {
  DB: D1Database;
  INVENTORY_CONTAINER: DurableObjectNamespace<InventoryContainer>;
  INVENTORY_API_TOKEN: string;
  INVENTORY_VERSION: WorkerVersionMetadata;
}

export class D1Gateway extends WorkerEntrypoint<Env> {
  async fetch(request: Request): Promise<Response> {
    if (
      request.method !== "POST" ||
      new URL(request.url).pathname !== "/query" ||
      !(await authorized(request.headers, this.env.INVENTORY_API_TOKEN))
    ) {
      return Response.json({ success: false, errors: [] }, { status: 403 });
    }
    try {
      const queries = parseQueries(await request.json());
      const statements = queries.map((query) =>
        this.env.DB.prepare(query.sql).bind(...query.params),
      );
      const result = await this.env.DB.batch(statements);
      return Response.json({ success: true, errors: [], result });
    } catch (error) {
      console.error("D1 gateway query failed", error);
      const message =
        error instanceof Error ? error.message : "D1 query failed";
      return Response.json(
        { success: false, errors: [{ message }] },
        { status: 500 },
      );
    }
  }
}

export class InventoryContainer extends DurableObject<Env> {
  private starting: Promise<void> | undefined;

  async fetch(request: Request): Promise<Response> {
    this.starting ??= this.startAndWait().finally(() => {
      this.starting = undefined;
    });
    await this.starting;
    const url = new URL(request.url);
    url.protocol = "http:";
    url.host = "container";
    const forwarded = new Request(url, request);
    forwarded.headers.delete("host");
    return this.ctx.container!.getTcpPort(8080).fetch(forwarded);
  }

  private async startAndWait(): Promise<void> {
    const container = this.ctx.container!;
    if (!container.running) {
      if (
        !this.env.INVENTORY_API_TOKEN ||
        this.env.INVENTORY_API_TOKEN.length < 24
      ) {
        throw new Error("INVENTORY_API_TOKEN is not configured");
      }
      await container.interceptOutboundHttp(
        "inventory.d1",
        this.ctx.exports.D1Gateway,
      );
      container.start({
        image: container.images.base,
        instance: "lite",
        enableInternet: false,
        env: {
          INVENTORY_API_TOKEN: this.env.INVENTORY_API_TOKEN,
          DATABASE_MODE: "d1",
          D1_ENDPOINT: "http://inventory.d1/query",
        },
      });
    }
    await container.setInactivityTimeout(60_000);
    let lastError: unknown;
    for (let attempt = 0; attempt < 100; attempt++) {
      try {
        const response = await container
          .getTcpPort(8080)
          .fetch("http://container/health", {
            signal: AbortSignal.timeout(1000),
          });
        await response.body?.cancel();
        if (!response.ok) {
          throw new Error(`Readiness returned HTTP ${response.status}`);
        }
        return;
      } catch (error) {
        lastError = error;
        await scheduler.wait(200);
      }
    }
    throw new Error("Inventory container readiness failed", {
      cause: lastError,
    });
  }
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const target = route(new URL(request.url).pathname);
    if (target === "missing") {
      return Response.json({ error: "Not found" }, { status: 404 });
    }
    if (target === "redirect") {
      const url = new URL(request.url);
      url.pathname += "/";
      return Response.redirect(url.toString(), 308);
    }
    if (
      target === "api" &&
      !(await authorized(request.headers, env.INVENTORY_API_TOKEN))
    ) {
      return Response.json(
        { error: "A valid token header or Bearer token is required" },
        {
          status: 401,
          headers: {
            "WWW-Authenticate": "Bearer",
            "Cache-Control": "no-store",
          },
        },
      );
    }
    try {
      // A previous Worker version can still have a warm container with an old image.
      // All persistent inventory data lives in D1, so each version can start fresh.
      return await env.INVENTORY_CONTAINER.getByName(
        `inventory:${env.INVENTORY_VERSION.id}`,
      ).fetch(request);
    } catch (error) {
      console.error("Inventory container request failed", error);
      return Response.json(
        { error: "Inventory API is temporarily unavailable" },
        { status: 503, headers: { "Cache-Control": "no-store" } },
      );
    }
  },
} satisfies ExportedHandler<Env>;
