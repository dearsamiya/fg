# Cloudflare AI chat Worker

Android app password login request (`type: "login"`) পাঠায়। Worker secret password যাচাই করে HMAC-স্বাক্ষরিত 12-hour session দেয়; chat request-এ সেই token যাচাই করে Cloudflare Workers AI চালায়। Password app/APK-তে রাখা হয় না; Firebase authentication লাগবে না। AI-এর কোনো offline fallback নেই।

Twostrangers auto-reply request-এ `source: "twostrangers"` থাকে। Worker AI-কে মানুষ সেজে পরিচয় দিতে নিষেধ করে; নতুন conversation-এর প্রথম auto-reply-তে AI পরিচয় স্পষ্ট করা হয়।

## AI Worker deploy

1. Cloudflare Dashboard → **Workers & Pages** থেকে Worker তৈরি করুন।
2. `cat-ai-worker.js`-এর code paste করে deploy করুন।
3. **Settings → Bindings** থেকে `AI` নামে Workers AI binding যোগ করুন।
4. **Settings → Variables and Secrets**-এ `CAT_ACCESS_PASSWORD` নামে secret দিন (কমপক্ষে ১৬ অক্ষরের unique random passphrase) এবং `CAT_SESSION_SECRET` নামে আলাদা secret দিন (কমপক্ষে ৩২ random characters)।
5. Worker URL-টি GitHub Actions secret `CAT_WORKER_URL`-এ রাখুন। Fallback Worker থাকলে একই দুই auth secret ও `AI` binding সেখানেও configure করুন, নইলে fallback auth করবে না।

Passphrase কখনো APK, GitHub source, বা app build secret-এ রাখবেন না। এটি app থেকে HTTPS-এ Worker-এ যায়। Cloudflare dashboard-এ Worker login endpoint-এর জন্য rate-limiting rule চালু রাখুন; passphrase জানে এমন কেউ session নিতে পারবে।

## Optional AI Worker registry

একাধিক AI Worker থাকলে:

1. `CSM-AI-Workers` নামে Workers KV namespace তৈরি করুন।
2. `ai-worker-registry.js` deploy করে `AI_WORKERS` নামে ওই KV namespace binding যোগ করুন।
3. KV-তে `workers` key হিসেবে Worker URL-গুলোর JSON array রাখুন; URL অবশ্যই HTTPS `*.workers.dev` হতে হবে, সর্বোচ্চ ৩২টি।
4. Registry URL-টি `CSM_AI_REGISTRY_URL` GitHub Actions secret-এ রাখুন।

App registry list পাঁচ মিনিট cache করে এবং তালিকার Worker-গুলো ক্রমানুসারে চেষ্টা করে। Worker code বদলালে Cloudflare Dashboard-এ সেটিও আলাদাভাবে redeploy করতে হবে।
