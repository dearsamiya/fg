# CSM AI Chat

একটি Android chat app: Cloudflare Workers AI, Twostrangers.bd-এর সীমিত auto-reply, এবং ঐচ্ছিক floating chat bubble। Music player, offline AI ও Firebase authentication নেই।

## Worker access password

The app sends the password over HTTPS to the configured Cloudflare Worker. The password is stored only as a Cloudflare Worker secret, never in the APK or GitHub source. The Worker returns a signed 12-hour session token. Use a unique random password of at least 16 characters; anyone who has it can use your AI Worker.

## Cloudflare Workers AI

- `CAT_WORKER_URL`-এ chat endpoint-এর HTTPS `*.workers.dev` URL দিন।
- Optional fallback-এর জন্য `CAT_WORKER_BACKUP_URL` এবং `CSM_AI_URL_V3`–`CSM_AI_URL_V9` দিন।
- Optional registry-এর জন্য `CSM_AI_REGISTRY_URL` secret দিন; KV `workers` তালিকায় সর্বোচ্চ ৩২টি AI Worker URL JSON array হিসেবে রাখুন।
- Worker-এ Workers AI binding `AI` থাকতে হবে এবং `CAT_ACCESS_PASSWORD` ও `CAT_SESSION_SECRET` secrets configure করতে হবে। Access password কমপক্ষে ১৬ অক্ষর, session secret কমপক্ষে ৩২ অক্ষরের random value হবে।
- Worker-এর code আলাদাভাবে Cloudflare-এ deploy হয়; এই repository-তে পরিবর্তনের পর ব্যবহৃত Worker-এও update deploy করুন।

AI reply পেতে internet দরকার। Internet বা সব Worker unavailable হলে app error দেখায়—কোনো offline AI response তৈরি করে না। Chat history এই device-এ locally রাখা হয়।

## Twostrangers.bd auto-reply

1. App-এ Worker access password দিয়ে sign in করুন।
2. **Enable Accessibility service** চাপুন; Android-এর Accessibility settings-এ CSM AI Chat service নিজে enable করুন।
3. App-এ **Auto Reply** চালু করে Chrome-এ `https://twostrangers.bd` খুলুন।

Service শুধু Chrome package এবং screen-এ দৃশ্যমান exact `twostrangers.bd` host যাচাই করে। Page-এর chat text পড়ে নতুন incoming message পেলে Cloudflare Worker-এ পাঠায়, AI reply message box-এ বসিয়ে Send করে। Auto Reply চালুর পর প্রথম scan-এ দৃশ্যমান chat-এর একেবারে শেষ message incoming এবং তার পরে outgoing reply না থাকলে সেটিকে unanswered ধরে উত্তর দেয়; এরপর কেবল নতুন incoming message-এ উত্তর দেয়। প্রথম auto-reply-তে AI পরিচয় জানায়। এটি chat শুরু করে না, **Next** চাপ দেয় না, অন্য app-এ message পড়ে বা পাঠায় না। Auto Reply toggle দিয়ে যেকোনো সময় থামানো যায়। Accessibility permission screen text পড়তে ও screen controls চালাতে পারে; কেবল app চালু করার পর Android Settings থেকে user নিজে permission দিলে তবেই কাজ করবে। Website-এর chat text Worker-এ পাঠানো হয়; automation history app-এ সংরক্ষণ করে না।

Chrome-এ keyboard খোলা থাকলে focused window keyboard হতে পারে, তাই service accessibility windows থেকে Chrome-এর window খুঁজে নেয় এবং screen on থাকলে প্রতি ২.৫ সেকেন্ডে chat scan করে। Send button-এর accessibility click কাজ না করলে composer-এর পাশের detected button-এ gesture tap করে; tap-এর পর chat transcript-এ AI reply দেখা না গেলে সেটি success বলে না। Gesture চালাতে Android Accessibility permission লাগবে; update-এর পর কাজ না করলে Settings-এ service একবার off/on করুন। Chat screen-এর Auto Reply panel-এ **Automation diagnostics** দেখুন: কোন window নেওয়া হয়েছে, host/chat/composer detection, incoming bubble count, Worker request, text-entry action এবং reply transcript-এ নিশ্চিত হয়েছে কি না দেখায়। Logs-এ chat message text, password বা session token লেখা হয় না।

Auto-detection কাজ না করলে Auto Reply বন্ধ রেখে floating chat চালু করুন, তারপর Chrome-এ Twostrangers খোলুন। Page detect হলে **WEB**, **TEXT**, **SEND** controls দেখা যাবে। **WEB** চাপুন, stranger-এর message copy/paste করে **Generate AI reply** দিন, দরকার হলে reply edit করুন। **TEXT** control-টি website composer-এর ওপর drag করে tap করলে AI reply বসবে। **SEND** control-টি site-এর send arrow-এর ওপর drag করে tap করলে overlay সরে গিয়ে ওই coordinate-এ send tap হবে; diagnostics/status-এ chat-এ reply দেখা গেছে কি না confirm হবে। Website থেকে message copy করে helper-এ paste করা এই manual mode-এর ধাপ।

Twostrangers-এর Chrome accessibility tree পরিবর্তিত হলে message detection বা Send button কাজ নাও করতে পারে। এই app-এ Android device-এ live test করা হয়নি; প্রথমে নিজের test chat-এ যাচাই করুন।

## Floating chat

App-এ sign in করার পর **Floating chat** চাপুন এবং Android-এর “Display over other apps” permission দিন। এরপর movable **AI** bubble অন্য app-এর ওপর থাকবে; bubble চাপলে chat খুলবে। App থেকে **Floating ON** চাপলে এটি বন্ধ হবে।

## Chrome extension

`browser-extension/`-এ Twostrangers.bd-এর জন্য Chrome extension আছে। `chrome://extensions` থেকে **Developer mode → Load unpacked** দিয়ে folder-টি load করুন। Extension-এর Options → Worker settings-এ Android app-এর configured HTTPS `*.workers.dev` URL ও access password দিয়ে sign in করুন। Options-এ human-like typing, typing speed, natural variation, reply delay, maximum reply length ও auto-send control করা যাবে। Options page খোলা রাখলে **Live reply activity**-তে detect হওয়া incoming text, AI reply, typing ও send confirmation live দেখা যায়; activity history local browser storage-এ থাকে। তারপর Twostrangers.bd-তে chat শুরু করার আগে extension popup থেকে **Auto Reply** চালু করুন। এটি enable করার সময় transcript-এ আগে থেকেই থাকা message-এ reply দেয় না; পরের incoming message-এর reply Worker-এ পাঠায়। বিস্তারিত setup ও সীমাবদ্ধতা `browser-extension/README.md`-এ আছে।

## Build

Repository-তে সম্পূর্ণ Android source আছে। `main` branch-এ source push হলে GitHub Actions Java 17 ও Gradle 8.9-এ signing key দিয়ে release APK build করে এবং GitHub Releases-এ প্রকাশ করে। চাইলে workflow-টি Actions tab থেকেও manually চালানো যায়।

GitHub Actions secret `CAT_WORKER_URL` এবং প্রয়োজনমতো fallback Worker URL secrets দিন। Build workflow signing key `signing` branch-এ রাখে; সেই branch প্রথমবার তৈরি হলে repository private হতে হবে।

Local build-এর জন্য Android SDK, Java 17 ও Gradle 8.9 দরকার। এরপর project root থেকে `gradle assembleDebug` চালান।
