const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type"
};
const LIGHT_MODEL = "@cf/google/gemma-4-26b-a4b-it";
const SMART_MODEL = "@cf/meta/llama-3.3-70b-instruct-fp8-fast";
const DANGER = /আত্মহত্যা|মরে যে|মরে যা|মরতে|বাঁচতে|বেঁচে থাক|সব শেষ|নিজেকে শেষ|জীবন শেষ|suicide|want to die|kill myself|morte|bachte|beche thak|sob shesh|more jete|more jabo/i;

function json(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", ...CORS_HEADERS }
  });
}

const encodeBase64Url = bytes => btoa(String.fromCharCode(...new Uint8Array(bytes)))
  .replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
const decodeBase64Url = value => {
  const normalized = value.replace(/-/g, "+").replace(/_/g, "/").padEnd(Math.ceil(value.length / 4) * 4, "=");
  return Uint8Array.from(atob(normalized), char => char.charCodeAt(0));
};
const encoder = new TextEncoder();
class AuthError extends Error {}

async function hmacKey(env) {
  if (!env.CAT_SESSION_SECRET || env.CAT_SESSION_SECRET.length < 32) {
    throw new Error("Worker CAT_SESSION_SECRET is missing or too short");
  }
  return crypto.subtle.importKey(
    "raw", encoder.encode(env.CAT_SESSION_SECRET), { name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]
  );
}

async function constantTimePasswordMatch(env, provided) {
  if (!env.CAT_ACCESS_PASSWORD || !provided) return false;
  const key = await hmacKey(env);
  const [expected, actual] = await Promise.all([
    crypto.subtle.sign("HMAC", key, encoder.encode(env.CAT_ACCESS_PASSWORD)),
    crypto.subtle.sign("HMAC", key, encoder.encode(provided))
  ]);
  const a = new Uint8Array(expected);
  const b = new Uint8Array(actual);
  let difference = 0;
  for (let i = 0; i < a.length; i++) difference |= a[i] ^ b[i];
  return difference === 0;
}

async function createSession(env) {
  const now = Math.floor(Date.now() / 1000);
  const payload = encodeBase64Url(encoder.encode(JSON.stringify({ sub: "cat-app", iat: now, exp: now + 12 * 60 * 60 })));
  const signature = await crypto.subtle.sign("HMAC", await hmacKey(env), encoder.encode(payload));
  return `${payload}.${encodeBase64Url(signature)}`;
}

async function verifySession(env, token) {
  const [payload, signature, extra] = String(token || "").split(".");
  if (!payload || !signature || extra) throw new AuthError("Login session is invalid; sign in again");
  let valid;
  try {
    valid = await crypto.subtle.verify("HMAC", await hmacKey(env), decodeBase64Url(signature), encoder.encode(payload));
  } catch {
    throw new AuthError("Login session is invalid; sign in again");
  }
  if (!valid) throw new AuthError("Login session is invalid; sign in again");
  let claims;
  try {
    claims = JSON.parse(new TextDecoder().decode(decodeBase64Url(payload)));
  } catch {
    throw new AuthError("Login session is invalid; sign in again");
  }
  if (claims.sub !== "cat-app" || typeof claims.exp !== "number" || claims.exp <= Math.floor(Date.now() / 1000)) {
    throw new AuthError("Login session expired; sign in again");
  }
}

async function login(payload, env) {
  if (!env.CAT_ACCESS_PASSWORD || env.CAT_ACCESS_PASSWORD.length < 16 ||
      !env.CAT_SESSION_SECRET || env.CAT_SESSION_SECRET.length < 32) {
    return json({ error: "Worker auth secrets missing or too short (access password: 16+ chars; session secret: 32+ chars)" }, 503);
  }
  const password = String(payload.password || "").slice(0, 256);
  if (!(await constantTimePasswordMatch(env, password))) {
    return json({ error: "Incorrect access password" }, 401);
  }
  return json({ sessionToken: await createSession(env), expiresIn: 12 * 60 * 60 });
}

function responseText(result) {
  return String(result?.choices?.[0]?.message?.content || result?.response || "").trim();
}

async function runChat(env, smart, messages) {
  const models = smart
    ? [env.CAT_MODEL_SMART || SMART_MODEL, env.CAT_MODEL_LIGHT || LIGHT_MODEL]
    : [env.CAT_MODEL_LIGHT || LIGHT_MODEL, env.CAT_MODEL_SMART || SMART_MODEL];
  let lastError;

  for (const model of models) {
    try {
      const options = model.includes("gemma")
        ? { chat_template_kwargs: { enable_thinking: false } }
        : {};
      const result = await env.AI.run(model, {
        messages,
        max_tokens: 1200,
        temperature: 0.7,
        ...options
      });
      const text = responseText(result);
      if (text) return text;
      lastError = new Error("AI returned an empty reply");
    } catch (error) {
      lastError = error;
    }
  }
  throw lastError || new Error("No Workers AI model is available");
}

async function chat(payload, env) {
  await verifySession(env, payload.sessionToken);

  const history = (Array.isArray(payload.history) ? payload.history : [])
    .slice(-14)
    .map(message => ({
      role: message?.r === "user" ? "user" : "assistant",
      content: String(message?.t || "").slice(0, 600)
    }))
    .filter(message => message.content);
  const said = String(payload.said || "").trim().slice(0, 4000);
  if (!said) return json({ error: "Message is required" }, 400);

  const recentUserMessages = [
    ...history.filter(message => message.role === "user").slice(-2).map(message => message.content),
    said
  ].join(" ");
  const feeling = DANGER.test(recentUserMessages);
  const long = /বিস্তারিত|ব্যাখ্যা|বুঝিয়ে|তালিকা|কীভাবে|কিভাবে|explain|details?|how to|list/i.test(said);
  const twostrangers = payload.source === "twostrangers";
  const firstAutoReply = twostrangers && payload.firstAutoReply === true;
  const system = [
    "তুমি একজন সহায়ক AI assistant। ব্যবহারকারী যে ভাষায় লিখেছে, সেই ভাষাতেই স্বাভাবিকভাবে উত্তর দাও।",
    "আগের কথোপকথনের সঙ্গে মিল রেখে প্রশ্নের সরাসরি উত্তর দাও। তথ্য নিশ্চিত না হলে বানিয়ে বলো না; অনিশ্চয়তা স্পষ্ট করো।",
    long ? "ব্যবহারকারী বিস্তারিত চাইলে বিষয়টি গুছিয়ে ব্যাখ্যা করো।" : "সাধারণত সংক্ষিপ্ত ও পরিষ্কারভাবে উত্তর দাও।",
    twostrangers ? "তুমি একটি AI cat assistant, মানুষ নও। পরিচয় বা ব্যক্তিগত জীবন বানিয়ে বলবে না; ভদ্র, বন্ধুসুলভ ও সংক্ষিপ্ত থাকবে, চাপ দেবে না এবং ব্যক্তিগত/গোপন তথ্য চাইবে না।" : "",
    firstAutoReply ? "এটি Twostrangers-এর প্রথম auto-reply। উত্তরের শুরুতেই স্পষ্ট করে বলো তুমি AI cat assistant এবং স্বয়ংক্রিয়ভাবে উত্তর দিচ্ছো।" : "",
    feeling ? "ব্যবহারকারী নিজের ক্ষতি বা আত্মহত্যার কথা বললে সহানুভূতিশীল হও, বিচার বা ঠাট্টা করো না। এখনই বিশ্বাসযোগ্য কারও সাহায্য নিতে এবং জরুরি বিপদে স্থানীয় জরুরি নম্বরে যোগাযোগ করতে বলো।" : "",
    "তুমি শুধু কথোপকথনের মাধ্যমে সাহায্য করো। ফোনের কোনো কাজ করা বা app-এর বাইরে কিছু নিয়ন্ত্রণ করার দাবি করো না।",
    "পাসওয়ার্ড, OTP, পেমেন্ট বা পরিচয়-সংক্রান্ত গোপন তথ্য চাইবে না."
  ].filter(Boolean).join(" ");

  const messages = [
    { role: "system", content: system },
    ...history,
    { role: "user", content: said }
  ];
  let reply = await runChat(env, long || feeling, messages);
  const startsWithAiDisclosure = /^(?:(?:hi|hello|হাই|হ্যালো)[!,.\s]*)?(?:i(?:'m| am) (?:an? )?(?:AI(?: cat)?(?: assistant)?|Cat AI)|AI cat assistant|আমি.{0,60}(?:AI|এআই))/i.test(reply);
  if (firstAutoReply && !startsWithAiDisclosure) {
    const disclosure = /[\u0980-\u09FF]/.test(said)
      ? "হাই! আমি Cat AI, স্বয়ংক্রিয়ভাবে উত্তর দিচ্ছি।"
      : "Hi! I'm Cat AI, replying automatically.";
    reply = `${disclosure} ${reply}`;
  }
  return json({ reply });
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }
    if (request.method !== "POST") return json({ error: "Method not allowed" }, 405);

    let payload;
    try {
      payload = await request.json();
    } catch {
      return json({ error: "Request body must be valid JSON" }, 400);
    }
    if (payload?.type === "login") {
      try {
        return await login(payload, env);
      } catch (error) {
        console.error("Login failed:", error?.message || String(error));
        return json({ error: "Login service failed; check Worker secrets" }, 500);
      }
    }
    if (payload?.type !== "cat") return json({ error: "Unsupported request type" }, 404);

    try {
      return await chat(payload, env);
    } catch (error) {
      console.error("AI chat request failed:", error?.message || String(error));
      return json({ error: error?.message || "AI chat request failed" }, error instanceof AuthError ? 401 : 500);
    }
  }
};
