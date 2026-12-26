const enabled = document.querySelector("#enabled");
const status = document.querySelector("#status");
const settings = document.querySelector("#settings");

async function refresh() {
  const values = await chrome.storage.local.get([
    "autoReplyEnabled",
    "lastStatus",
    "workerSessionExpiry",
    "workerSessionToken"
  ]);
  const hasSession = values.workerSessionToken &&
    Number.isFinite(values.workerSessionExpiry) &&
    values.workerSessionExpiry > Date.now();
  enabled.checked = values.autoReplyEnabled === true;
  enabled.disabled = !hasSession;
  status.textContent = values.lastStatus ||
    (hasSession ? "Worker connected." : "Worker sign-in required.");
}

enabled.addEventListener("change", async () => {
  enabled.disabled = true;
  const response = await chrome.runtime.sendMessage({
    type: "setEnabled",
    enabled: enabled.checked
  });
  if (response?.error) status.textContent = response.error;
  await refresh();
});

settings.addEventListener("click", () => chrome.runtime.openOptionsPage());
chrome.storage.onChanged.addListener(() => void refresh());
void refresh();
