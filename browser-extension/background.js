const STORAGE = {
  enabled: "autoReplyEnabled",
  lastStatus: "lastStatus",
  activityLog: "activityLog",
  sessionExpiry: "workerSessionExpiry",
  sessionToken: "workerSessionToken",
  workerUrl: "workerUrl"
};

const MAX_HISTORY = 14;
const MAX_MESSAGE_LENGTH = 600;
const MAX_ACTIVITY_EVENTS = 40;
let activityWriteQueue = Promise.resolve();

function validWorkerUrl(value) {
  try {
    const url = new URL(value.trim());
    return url.protocol === "https:" &&
      url.hostname.toLowerCase().endsWith(".workers.dev") &&
      !url.username &&
      !url.password &&
      !url.search &&
      !url.hash &&
      (url.port === "" || url.port === "443");
  } catch {
    return false;
  }
}

function isTwostrangersUrl(value) {
  try {
    const url = new URL(value);
    return url.protocol === "https:" &&
      ["twostrangers.bd", "www.twostrangers.bd"].includes(url.hostname.toLowerCase());
  } catch {
    return false;
  }
}

async function setStatus(status) {
  await chrome.storage.local.set({ [STORAGE.lastStatus]: status });
}

function addActivityEvent(event) {
  activityWriteQueue = activityWriteQueue.catch(() => {}).then(async () => {
    const values = await chrome.storage.local.get([STORAGE.activityLog]);
    const current = Array.isArray(values[STORAGE.activityLog]) ? values[STORAGE.activityLog] : [];
    const safeEvent = {
      id: crypto.randomUUID(),
      timestamp: Date.now(),
      stage: String(event.stage || "info").slice(0, 32),
      message: String(event.message || "").slice(0, 1200),
      reply: String(event.reply || "").slice(0, 1200),
      detail: String(event.detail || "").slice(0, 500)
    };
    await chrome.storage.local.set({
      [STORAGE.activityLog]: [...current, safeEvent].slice(-MAX_ACTIVITY_EVENTS)
    });
  });
  return activityWriteQueue;
}

async function postWorker(url, payload) {
  const response = await fetch(url, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(payload),
    signal: AbortSignal.timeout(30_000)
  });
  const result = await response.json().catch(() => null);
  if (!response.ok) {
    throw new Error(result?.error || `Worker returned HTTP ${response.status}`);
  }
  if (!result || typeof result !== "object" || result.error) {
    throw new Error(result?.error || "Worker returned an invalid response");
  }
  return result;
}

async function login({ workerUrl, password }) {
  const normalizedUrl = typeof workerUrl === "string" ? workerUrl.trim() : "";
  if (!validWorkerUrl(normalizedUrl)) {
    throw new Error("HTTPS *.workers.dev Worker URL দিন।");
  }
  if (typeof password !== "string" || password.length < 1) {
    throw new Error("Worker access password লিখুন।");
  }

  const result = await postWorker(normalizedUrl, { type: "login", password });
  if (typeof result.sessionToken !== "string" ||
      !result.sessionToken ||
      !Number.isFinite(result.expiresIn) ||
      result.expiresIn <= 0) {
    throw new Error("Worker valid login session ফেরত দেয়নি।");
  }

  await chrome.storage.local.set({
    [STORAGE.enabled]: false,
    [STORAGE.lastStatus]: "Worker sign-in সফল। Auto Reply চালু করতে popup-এর switch চাপুন।",
    [STORAGE.sessionExpiry]: Date.now() + result.expiresIn * 1000,
    [STORAGE.sessionToken]: result.sessionToken,
    [STORAGE.workerUrl]: normalizedUrl
  });
  return { ok: true };
}

async function getSession() {
  const values = await chrome.storage.local.get([
    STORAGE.sessionExpiry,
    STORAGE.sessionToken,
    STORAGE.workerUrl
  ]);
  const token = values[STORAGE.sessionToken];
  const workerUrl = values[STORAGE.workerUrl];
  const expiresAt = values[STORAGE.sessionExpiry];
  if (!token || !Number.isFinite(expiresAt) || expiresAt <= Date.now()) {
    await chrome.storage.local.set({
      [STORAGE.enabled]: false,
      [STORAGE.lastStatus]: "Worker session নেই বা মেয়াদ শেষ। Settings থেকে আবার sign in করুন।"
    });
    return null;
  }
  if (!validWorkerUrl(workerUrl)) {
    throw new Error("Worker URL settings-এ আবার sign in করুন।");
  }
  return { token, workerUrl };
}

async function setEnabled(enabled) {
  if (enabled) {
    const session = await getSession();
    if (!session) throw new Error("Auto Reply চালুর আগে Worker-এ sign in করুন।");
    await chrome.storage.local.set({
      [STORAGE.enabled]: true,
      [STORAGE.lastStatus]: "Auto Reply চালু। শুধু নতুন incoming message-এ উত্তর দেবে।"
    });
  } else {
    await chrome.storage.local.set({
      [STORAGE.enabled]: false,
      [STORAGE.lastStatus]: "Auto Reply বন্ধ।"
    });
  }
  return { ok: true };
}

async function generateReply(message, sender) {
  if (!isTwostrangersUrl(sender.tab?.url || "")) {
    throw new Error("Reply request শুধু Twostrangers.bd page থেকে অনুমোদিত।");
  }
  const settings = await chrome.storage.local.get([STORAGE.enabled]);
  if (!settings[STORAGE.enabled]) {
    throw new Error("Auto Reply বন্ধ আছে।");
  }
  const session = await getSession();
  if (!session) throw new Error("Worker session নেই। আবার sign in করুন।");

  const said = typeof message.said === "string" ? message.said.trim().slice(0, 4000) : "";
  if (!said) throw new Error("Incoming message খালি।");
  const history = Array.isArray(message.history)
    ? message.history.slice(-MAX_HISTORY).map(entry => ({
      r: entry?.r === "assistant" ? "assistant" : "user",
      t: typeof entry?.t === "string" ? entry.t.trim().slice(0, MAX_MESSAGE_LENGTH) : ""
    })).filter(entry => entry.t)
    : [];

  try {
    const result = await postWorker(session.workerUrl, {
      type: "cat",
      source: "twostrangers",
      sessionToken: session.token,
      history,
      firstAutoReply: message.firstAutoReply === true,
      said
    });
    const reply = typeof result.reply === "string" ? result.reply.trim() : "";
    if (!reply) throw new Error("Worker খালি reply দিয়েছে।");
    await setStatus("AI reply তৈরি হয়েছে; page-এ পাঠানো হচ্ছে।");
    return { reply };
  } catch (error) {
    if (/session.*(invalid|expired)|sign in again/i.test(error.message)) {
      await chrome.storage.local.set({
        [STORAGE.enabled]: false,
        [STORAGE.sessionExpiry]: 0,
        [STORAGE.sessionToken]: "",
        [STORAGE.lastStatus]: "Worker session শেষ। Settings থেকে আবার sign in করুন।"
      });
    }
    throw error;
  }
}

async function testWorker() {
  const session = await getSession();
  if (!session) throw new Error("Worker session নেই। আগে Worker URL ও password দিয়ে Sign in করুন।");
  const result = await postWorker(session.workerUrl, {
    type: "cat",
    source: "twostrangers",
    sessionToken: session.token,
    history: [],
    firstAutoReply: false,
    said: "Hi"
  });
  const reply = typeof result.reply === "string" ? result.reply.trim() : "";
  if (!reply) throw new Error("Worker valid reply ফেরত দেয়নি।");
  await setStatus(`Worker test successful। Example reply: ${reply.slice(0, 80)}`);
  return { ok: true, reply };
}

chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
  let task;
  switch (message?.type) {
    case "login":
      task = login(message);
      break;
    case "setEnabled":
      task = setEnabled(message.enabled === true);
      break;
    case "generateReply":
      task = generateReply(message, sender);
      break;
    case "status":
      task = setStatus(String(message.status || "").slice(0, 240)).then(() => ({ ok: true }));
      break;
    case "activity":
      task = addActivityEvent(message.event || {}).then(() => ({ ok: true }));
      break;
    case "clearActivity":
      task = chrome.storage.local.set({ [STORAGE.activityLog]: [] }).then(() => ({ ok: true }));
      break;
    case "testWorker":
      task = testWorker();
      break;
    default:
      return false;
  }

  task.then(sendResponse).catch(async error => {
    const detail = error?.message || "Unknown extension error";
    await setStatus(detail);
    sendResponse({ error: detail });
  });
  return true;
});
