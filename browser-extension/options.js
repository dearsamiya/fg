const form = document.querySelector("#login");
const workerUrl = document.querySelector("#worker-url");
const password = document.querySelector("#password");
const submit = document.querySelector("#submit");
const status = document.querySelector("#status");
const typeNaturally = document.querySelector("#type-naturally");
const autoSend = document.querySelector("#auto-send");
const typingSpeed = document.querySelector("#typing-speed");
const speedJitter = document.querySelector("#speed-jitter");
const replyDelay = document.querySelector("#reply-delay");
const maxReplyLength = document.querySelector("#max-reply-length");
const saveBehavior = document.querySelector("#save-behavior");
const testWorker = document.querySelector("#test-worker");

const defaults = {
  typeNaturally: true,
  autoSend: true,
  typingSpeedMs: 70,
  speedJitterPercent: 35,
  replyDelayMs: 900,
  maxReplyLength: 500
};

function bindOutput(input, output, suffix) {
  const update = () => {
    output.textContent = `${input.value} ${suffix}`;
  };
  input.addEventListener("input", update);
  update();
}

bindOutput(typingSpeed, document.querySelector("#typing-speed-output"), "ms / character");
bindOutput(speedJitter, document.querySelector("#speed-jitter-output"), "%");
bindOutput(replyDelay, document.querySelector("#reply-delay-output"), "ms");
bindOutput(maxReplyLength, document.querySelector("#max-reply-length-output"), "characters");

chrome.storage.local.get(["workerUrl", ...Object.keys(defaults)], values => {
  workerUrl.value = values.workerUrl || "";
  typeNaturally.checked = values.typeNaturally ?? defaults.typeNaturally;
  autoSend.checked = values.autoSend ?? defaults.autoSend;
  typingSpeed.value = values.typingSpeedMs ?? defaults.typingSpeedMs;
  speedJitter.value = values.speedJitterPercent ?? defaults.speedJitterPercent;
  replyDelay.value = values.replyDelayMs ?? defaults.replyDelayMs;
  maxReplyLength.value = values.maxReplyLength ?? defaults.maxReplyLength;

  typingSpeed.dispatchEvent(new Event("input"));
  speedJitter.dispatchEvent(new Event("input"));
  replyDelay.dispatchEvent(new Event("input"));
  maxReplyLength.dispatchEvent(new Event("input"));
});

form.addEventListener("submit", async event => {
  event.preventDefault();
  submit.disabled = true;
  status.textContent = "Worker-এ sign in হচ্ছে…";
  try {
    const response = await chrome.runtime.sendMessage({
      type: "login",
      workerUrl: workerUrl.value,
      password: password.value
    });
    if (response?.error) throw new Error(response.error);
    password.value = "";
    status.textContent = "Sign-in সফল। Extension popup থেকে Auto Reply চালু করুন।";
  } catch (error) {
    status.textContent = error?.message || "Sign-in ব্যর্থ।";
  } finally {
    submit.disabled = false;
  }
});

saveBehavior.addEventListener("click", async () => {
  saveBehavior.disabled = true;
  await chrome.storage.local.set({
    typeNaturally: typeNaturally.checked,
    autoSend: autoSend.checked,
    typingSpeedMs: Number(typingSpeed.value),
    speedJitterPercent: Number(speedJitter.value),
    replyDelayMs: Number(replyDelay.value),
    maxReplyLength: Number(maxReplyLength.value)
  });
  status.textContent = "Reply control save হয়েছে।";
  saveBehavior.disabled = false;
});

testWorker.addEventListener("click", async () => {
  testWorker.disabled = true;
  status.textContent = "Worker থেকে test reply নেওয়া হচ্ছে…";
  try {
    const response = await chrome.runtime.sendMessage({ type: "testWorker" });
    if (response?.error) throw new Error(response.error);
    status.textContent = `Worker test successful: ${response.reply}`;
  } catch (error) {
    status.textContent = error?.message || "Worker test ব্যর্থ।";
  } finally {
    testWorker.disabled = false;
  }
});
