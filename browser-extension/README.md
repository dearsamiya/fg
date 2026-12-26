# CSM AI Chat Companion for Chrome

This Manifest V3 extension detects new incoming Twostrangers.bd chat messages and can send a reply through the same Cloudflare AI Worker used by the Android app.

## Install

1. Open `chrome://extensions` and turn on **Developer mode**.
2. Choose **Load unpacked** and select this `browser-extension` folder.
3. Extension icon-e right-click করে **Options** বা popup-এর **Worker settings** open করুন।
4. **Worker URL**-এ Android app-এর configured HTTPS `*.workers.dev` URL দিন। Example: `https://my-worker-name.workers.dev`
5. একই Worker-এর access password দিন এবং **Sign in** করুন।
6. **Options → Auto Reply controls**-এ human-like typing, typing speed, speed variation, reply delay, maximum reply length এবং auto-send configure করুন।
7. Open Twostrangers.bd, enable **Auto Reply** in the extension popup, then start a chat.

The extension ignores messages already present when it is enabled. It only handles later incoming `.msg-them` messages in `#rc-msgs`; it does not start, skip, or end chats. It waits for `#rc-text` and `#rc-send` to be enabled, and will not overwrite text already in the composer.

The Worker access password is sent to the configured Worker over HTTPS and is not stored. The signed Worker session token is stored in the browser until expiry. Incoming chat text and recent transcript context are sent to the Worker to generate replies. Auto Reply can be turned off from the extension popup at any time.

The extension has not been live-tested against the site. Page changes, account state, or site automation rules may prevent detection or sending; verify it in a test chat before relying on it.

When an incoming message is detected, the popup status first shows `Incoming detected`, then `Worker reply received` and then `Reply typing` or `Send`/confirmation state. If it stays at `Auto Reply` without any detected-message status, reload the unpacked extension and refresh the Twostrangers tab, then send a new test message after extension enablement.

Keep the extension **Options** tab open to see the live activity log: detected incoming text, generated AI reply, typing progress, send click, and transcript confirmation. The recent activity log is stored locally in Chrome and can be cleared with **Clear**.
