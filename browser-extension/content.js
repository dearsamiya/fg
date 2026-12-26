(() => {
  const ENABLED_KEY = "autoReplyEnabled";
  const STATUS_MESSAGE = "status";
  const CHAT_SELECTOR = "#rc-msgs";
  const MAX_HISTORY = 14;

  let enabled = false;
  let initialized = false;
  let activeChatId = null;
  let waitingForFirstChat = false;
  let busy = false;
  let behavior = {
    typeNaturally: true,
    autoSend: true,
    typingSpeedMs: 70,
    speedJitterPercent: 35,
    replyDelayMs: 900,
    maxReplyLength: 500
  };
  const seenIncoming = new Set();

  function randomDelay(base, jitterPercent) {
    if (jitterPercent <= 0) return base;
    const ratio = jitterPercent / 100;
    const varied = base * (1 - ratio / 2 + Math.random() * ratio);
    return Math.max(15, Math.round(varied));
  }

  function punctuationPause(text, index) {
    if (/[,;:!?]/.test(text[index] || "")) return 150;
    if (/\s/.test(text[index] || "")) return 110;
    if (["।", "?", "!"].includes(text[index] || "")) return 260;
    return 0;
  }

  function setComposerValue(composer, value) {
    const setter = Object.getOwnPropertyDescriptor(
      HTMLTextAreaElement.prototype,
      "value"
    )?.set;
    if (!setter) throw new Error("Composer-এ text বসানো যায়নি।");
    composer.focus();
    composer.setSelectionRange(composer.value.length, composer.value.length);
    composer.dispatchEvent(new KeyboardEvent("beforeinput", {
      bubbles: true,
      cancelable: true,
      key: value.slice(-1),
      inputType: "insertText"
    }));
    setter.call(composer, value);
    composer.dispatchEvent(new InputEvent("input", {
      bubbles: true,
      inputType: "insertText",
      data: value
    }));
    composer.dispatchEvent(new KeyboardEvent("keyup", {
      bubbles: true,
      key: value.slice(-1)
    }));
    composer.dispatchEvent(new Event("change", { bubbles: true }));
  }

  async function humanType(composer, chatId, incomingId, text) {
    setComposerValue(composer, "");
    await new Promise(resolve => setTimeout(resolve, behavior.replyDelayMs));

    for (let index = 0; index < text.length; index++) {
      if (!currentPageMatches(chatId, incomingId) || !enabled) {
        setComposerValue(composer, "");
        throw new Error("Chat বদলেছে বা Auto Reply বন্ধ হয়েছে; typing বন্ধ করা হলো।");
      }
      setComposerValue(composer, text.slice(0, index + 1));
      const pause = punctuationPause(text, index);
      await new Promise(resolve => setTimeout(resolve,
        randomDelay(behavior.typingSpeedMs, behavior.speedJitterPercent) + pause
      ));
    }
  }

  function transcript() {
    const list = document.querySelector(CHAT_SELECTOR);
    if (!list) return null;

    const code = list.querySelector(".msg-system.msg-code")?.textContent || "";
    const chatId = code.match(/\bchat\s+([a-z0-9-]{3,32})\b/i)?.[1]
      || list.getAttribute("data-chat-id")
      || "twostrangers-active-chat";

    const messages = [...list.querySelectorAll(".msg")]
      .filter(node => !node.classList.contains("msg-system"))
      .map((node, index) => {
        const ariaLabel = node.getAttribute("aria-label") || "";
        const classId = Array.from(node.classList)
          .find(className => /^msg-(?:id|data)-/.test(className));
        const id = node.getAttribute("data-id") ||
          classId ||
          (ariaLabel.startsWith("Stranger:")
            ? `stranger-${index}`
            : `message-${index}`);
        const role = (
          node.classList.contains("msg-them") ||
          node.classList.contains("msg-stranger") ||
          node.classList.contains("msg-incoming") ||
          ariaLabel.startsWith("Stranger:")
        ) ? "user" : "assistant";
        return {
          id,
          role,
          text: (node.querySelector(".txt")?.textContent || node.textContent || "").trim()
        };
      })
      .filter(message => message.text);

    return { list, chatId, messages };
  }

  function incomingKey(chatId, message) {
    return `${chatId}|${message.id || "text"}|${message.text}`;
  }

  function postStatus(status) {
    chrome.runtime.sendMessage({ type: STATUS_MESSAGE, status }, () => {
      void chrome.runtime.lastError;
    });
  }

  function postActivity(stage, details = {}) {
    chrome.runtime.sendMessage({
      type: "activity",
      event: { stage, ...details }
    }, () => {
      void chrome.runtime.lastError;
    });
  }

  function latestIncoming(snapshot) {
    const latest = snapshot?.messages.at(-1);
    return latest?.role === "user" ? latest : null;
  }

  function rememberExisting(snapshot, leaveLatestUnseen = false) {
    if (activeChatId !== snapshot.chatId) seenIncoming.clear();
    activeChatId = snapshot.chatId;
    const latest = leaveLatestUnseen ? latestIncoming(snapshot) : null;
    for (const message of snapshot.messages) {
      if (message.role === "user" && message !== latest) {
        seenIncoming.add(incomingKey(snapshot.chatId, message));
      }
    }
  }

  function currentPageMatches(chatId, incomingId) {
    const current = transcript();
    const latest = latestIncoming(current);
    return enabled &&
      current?.chatId === chatId &&
      latest?.id === incomingId;
  }

  async function waitForSentReply(chatId, incomingId, reply) {
    const deadline = Date.now() + 4000;
    while (Date.now() < deadline) {
      const current = transcript();
      if (current?.chatId !== chatId) return false;
      if (current.messages.some(message =>
        message.role === "assistant" && message.text === reply
      )) return true;
      if (latestIncoming(current)?.id !== incomingId) return false;
      await new Promise(resolve => setTimeout(resolve, 200));
    }
    return false;
  }

  async function handleNewMessage() {
    if (!enabled || busy) return;
    const snapshot = transcript();
    if (!snapshot) return;

    if (!initialized) {
      initialized = true;
      rememberExisting(snapshot);
      return;
    }
    if (waitingForFirstChat) {
      waitingForFirstChat = false;
      rememberExisting(snapshot, true);
    }
    if (snapshot.chatId !== activeChatId) {
      rememberExisting(snapshot);
      return;
    }

    const incoming = latestIncoming(snapshot);
    if (!incoming) return;
    const key = incomingKey(snapshot.chatId, incoming);
    if (seenIncoming.has(key)) return;
    seenIncoming.add(key);
    busy = true;
    postStatus(`Incoming detected: ${incoming.text.slice(0, 80)}`);
    postActivity("incoming", {
      message: incoming.text,
      detail: `Chat ${snapshot.chatId}`
    });

    try {
      const history = snapshot.messages.slice(-MAX_HISTORY).map(({ role, text }) => ({
        r: role,
        t: text.slice(0, 600)
      }));
      const result = await chrome.runtime.sendMessage({
        type: "generateReply",
        said: incoming.text,
        history: history.slice(0, -1),
        firstAutoReply: false
      });
      if (result?.error) throw new Error(result.error);
      const reply = result?.reply?.trim();
      if (!reply) throw new Error("Worker reply পাওয়া যায়নি।");
      postStatus(`Worker reply received (${reply.length} chars)। Text box-এ typing হচ্ছে।`);
      postActivity("reply_generated", { reply });
      if (!currentPageMatches(snapshot.chatId, incoming.id)) {
        postStatus("Chat বদলে গেছে বা নতুন message এসেছে; পুরোনো reply পাঠানো হয়নি।");
        postActivity("failed", { detail: "Chat বদলে গেছে; reply পাঠানো হয়নি।" });
        return;
      }

      const composer = document.querySelector("#rc-text");
      const send = document.querySelector("#rc-send");
      if (!(composer instanceof HTMLTextAreaElement) ||
          !(send instanceof HTMLButtonElement) ||
          composer.disabled ||
          send.disabled ||
          composer.value.trim()) {
        throw new Error("Chat composer ready নয় বা এতে আগে থেকেই লেখা আছে; reply পাঠানো হয়নি।");
      }

      const limitedReply = reply.slice(0, behavior.maxReplyLength);
      if (behavior.typeNaturally) {
        postActivity("typing_started", { reply: limitedReply });
        await humanType(composer, snapshot.chatId, incoming.id, limitedReply);
      } else {
        postActivity("typing_started", { reply: limitedReply });
        setComposerValue(composer, limitedReply);
        await new Promise(resolve => setTimeout(resolve, 100));
      }
      postActivity("typed", { reply: limitedReply });

      if (!currentPageMatches(snapshot.chatId, incoming.id) || send.disabled) {
        const sendDeadline = Date.now() + 2500;
        while (send.disabled && Date.now() < sendDeadline) {
          await new Promise(resolve => setTimeout(resolve, 100));
        }
      }

      if (!currentPageMatches(snapshot.chatId, incoming.id) || send.disabled) {
        setComposerValue(composer, "");
        throw new Error("Chat বদলেছে বা Send button ready হয়নি; reply পাঠানো হয়নি।");
      }

      if (!behavior.autoSend) {
        postStatus("Reply typing শেষ হয়েছে। Auto-send বন্ধ আছে; box থেকে review করে manually Send করুন।");
        postActivity("send_skipped", { detail: "Auto-send বন্ধ; reply text box-এ আছে।" });
        return;
      }

      postActivity("send_clicked", { reply: limitedReply });
      send.click();
      const confirmed = await waitForSentReply(snapshot.chatId, incoming.id, limitedReply);
      postStatus(confirmed
        ? "Reply chat transcript-এ confirm হয়েছে।"
        : "Send চাপা হয়েছে, কিন্তু transcript-এ reply confirm হয়নি।");
      postActivity(confirmed ? "sent_confirmed" : "sent_unconfirmed", {
        reply: limitedReply,
        detail: confirmed
          ? "Reply chat transcript-এ দেখা গেছে।"
          : "Send চাপা হয়েছে, transcript-এ reply দেখা যায়নি।"
      });
    } catch (error) {
      postStatus(`Auto Reply ব্যর্থ: ${error?.message || "অজানা সমস্যা"}`);
      postActivity("failed", { detail: error?.message || "অজানা সমস্যা" });
    } finally {
      busy = false;
      queueMicrotask(() => void handleNewMessage());
    }
  }

  const observer = new MutationObserver(() => void handleNewMessage());
  observer.observe(document.documentElement, { childList: true, subtree: true });

  chrome.storage.local.get([
    ENABLED_KEY,
    "typeNaturally",
    "autoSend",
    "typingSpeedMs",
    "speedJitterPercent",
    "replyDelayMs",
    "maxReplyLength"
  ], values => {
    behavior = {
      typeNaturally: values.typeNaturally ?? true,
      autoSend: values.autoSend ?? true,
      typingSpeedMs: Number(values.typingSpeedMs ?? 70),
      speedJitterPercent: Number(values.speedJitterPercent ?? 35),
      replyDelayMs: Number(values.replyDelayMs ?? 900),
      maxReplyLength: Number(values.maxReplyLength ?? 500)
    };
    enabled = values[ENABLED_KEY] === true;
    if (!enabled) return;
    if (transcript()) {
      void handleNewMessage();
    } else {
      initialized = true;
      waitingForFirstChat = true;
    }
  });

  chrome.storage.onChanged.addListener((changes, area) => {
    if (area !== "local") return;
    if (changes.typeNaturally) behavior.typeNaturally = changes.typeNaturally.newValue;
    if (changes.autoSend) behavior.autoSend = changes.autoSend.newValue;
    if (changes.typingSpeedMs) behavior.typingSpeedMs = Number(changes.typingSpeedMs.newValue);
    if (changes.speedJitterPercent) behavior.speedJitterPercent = Number(changes.speedJitterPercent.newValue);
    if (changes.replyDelayMs) behavior.replyDelayMs = Number(changes.replyDelayMs.newValue);
    if (changes.maxReplyLength) behavior.maxReplyLength = Number(changes.maxReplyLength.newValue);

    if (changes[ENABLED_KEY]) {
      enabled = changes[ENABLED_KEY].newValue === true;
      if (!enabled) {
        initialized = false;
        activeChatId = null;
        waitingForFirstChat = false;
        seenIncoming.clear();
        return;
      }
      const snapshot = transcript();
      if (snapshot) {
        initialized = true;
        rememberExisting(snapshot);
      } else {
        initialized = true;
        waitingForFirstChat = true;
      }
    }
  });
})();
