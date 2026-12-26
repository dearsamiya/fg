const MAX_WORKERS = 32;

function response(body, status = 200) {
  return new Response(status === 204 ? null : JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Methods": "GET, OPTIONS",
      "Access-Control-Allow-Headers": "Content-Type",
    },
  });
}

function validWorkerUrl(value) {
  try {
    const url = new URL(value);
    return url.protocol === "https:" &&
      url.hostname.endsWith(".workers.dev") &&
      !url.username && !url.password &&
      (url.port === "" || url.port === "443") &&
      !url.search && !url.hash;
  } catch {
    return false;
  }
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") return response({}, 204);
    if (request.method !== "GET") return response({ error: "Method not allowed" }, 405);

    if (!env.AI_WORKERS) return response({ error: "AI_WORKERS KV binding is missing" }, 503);
    const raw = await env.AI_WORKERS.get("workers");
    if (raw === null) return response({ error: "Worker list is not configured" }, 503);

    let workers;
    try {
      workers = JSON.parse(raw);
    } catch {
      return response({ error: "Worker list must be valid JSON" }, 500);
    }

    if (!Array.isArray(workers) || workers.length > MAX_WORKERS ||
        workers.some((url) => typeof url !== "string" || !validWorkerUrl(url))) {
      return response({ error: "Worker list must be an array of up to 32 HTTPS workers.dev URLs" }, 500);
    }

    return response({ workers: [...new Set(workers)] });
  },
};
