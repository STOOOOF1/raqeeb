// عامل الخدمة لتطبيق الوالدين: يستقبل إشعارات Push حتى والتطبيق مغلق،
// ويحفظ ملفات التطبيق محليًا ليفتح فورًا (stale-while-revalidate):
// تُعرض النسخة المحفوظة مباشرة، وتُجلب الأحدث في الخلفية فتظهر في الفتح التالي.
// كل الملفات (الصفحة والسكربتات) تُحدَّث في الزيارة نفسها، فلا تختلط نسخة قديمة بجديدة.
// غيّر CACHE إذا أردت إجبار الجميع على تنزيل كل شيء من جديد.
const CACHE = 'raqeeb-v1';

self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (e) => e.waitUntil((async () => {
  for (const k of await caches.keys()) if (k !== CACHE) await caches.delete(k);
  await self.clients.claim();
})()));

let notified = false;
const tag = (r) => r && (r.headers.get('etag') || r.headers.get('last-modified'));
async function revalidate(req, cache, old) {
  const res = await fetch(req, { cache: 'no-cache' });
  if (res.ok && res.type === 'basic' && !res.redirected) {
    await cache.put(req, res.clone());
    // نسخة جديدة نُشرت: يُخبر التطبيق مرة واحدة ليعرض تنبيهًا
    if (old && !notified && tag(old) && tag(res) && tag(old) !== tag(res)) {
      notified = true;
      for (const c of await self.clients.matchAll({ type: 'window' })) c.postMessage({ type: 'ck-update' });
    }
  }
  return res;
}

self.addEventListener('fetch', (e) => {
  const req = e.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  if (url.origin !== location.origin || url.pathname.endsWith('/sw.js')) return; // Supabase وغيره: مباشرة من الشبكة
  e.respondWith((async () => {
    const cache = await caches.open(CACHE);
    const key = req.mode === 'navigate' ? url.origin + url.pathname : req; // الصفحة بلا معاملات
    const hit = await cache.match(key);
    const net = revalidate(key, cache, hit);
    if (hit) { e.waitUntil(net.catch(() => {})); return hit; }
    if (req.mode === 'navigate') { e.waitUntil(net.catch(() => {})); return fetch(req); } // أول زيارة: طلب المتصفح نفسه (يحفظ التحويلات)
    return net;
  })());
});

self.addEventListener('push', (e) => {
  let d = {};
  try { d = e.data.json(); } catch { /* حمولة غير متوقعة */ }
  e.waitUntil(self.registration.showNotification(d.title || 'رقيب', {
    body: d.body || '', tag: d.tag || 'raqeeb', renotify: true,
    icon: 'icon-192.png', badge: 'icon-192.png', dir: 'rtl', lang: 'ar',
  }));
});

self.addEventListener('notificationclick', (e) => {
  e.notification.close();
  e.waitUntil((async () => {
    const all = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
    const open = all.find((c) => c.url.includes('/parent/'));
    if (open) return open.focus();
    return self.clients.openWindow('./');
  })());
});
