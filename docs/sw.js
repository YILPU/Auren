// Guarda la app en el dispositivo para que abra sin internet, y la actualiza sola cuando hay conexión.
const C = 'surco-v5';
const FILES = ['./', 'index.html', 'peerjs.min.js', 'manifest.webmanifest', 'icon-180.png', 'icon-192.png', 'icon-512.png'];

self.addEventListener('install', e => {
  // cache: 'reload' evita guardar una copia vieja de la caché del navegador.
  e.waitUntil(caches.open(C)
    .then(c => c.addAll(FILES.map(f => new Request(f, { cache: 'reload' }))))
    .then(() => self.skipWaiting()));
});
self.addEventListener('activate', e => {
  // Solo borra versiones viejas de Auren: en GitHub Pages el origen se comparte con otras apps.
  e.waitUntil((async () => {
    const old = (await caches.keys()).filter(x => x.startsWith('surco-') && x !== C);
    await Promise.all(old.map(x => caches.delete(x)));
    await self.clients.claim();
    // Las versiones 1 a 4 se quedaban mostrando la copia anterior: se recargan una vez.
    if (old.some(x => /^surco-v[1-4]$/.test(x)))
      for (const w of await self.clients.matchAll({ type: 'window' })) w.navigate(w.url).catch(() => {});
  })());
});
self.addEventListener('fetch', e => {
  const u = new URL(e.request.url);
  if (e.request.method !== 'GET' || u.origin !== location.origin || u.pathname.endsWith('.apk')) return;
  e.respondWith((async () => {
    const c = await caches.open(C), nav = e.request.mode === 'navigate';
    const hit = await c.match(nav ? './' : e.request, { ignoreSearch: true });
    const net = fetch(nav ? new Request(u.href, { cache: 'no-cache' }) : e.request)
      .then(async r => { if (r.ok) await c.put(nav ? './' : e.request, r.clone()); return r; });
    e.waitUntil(net.catch(() => {}));
    if (!hit) return net;
    if (!nav) return hit;
    // La página: primero la versión nueva; sin internet o con red lenta, la guardada.
    return Promise.race([net.then(r => r.ok ? r : hit, () => hit), new Promise(r => setTimeout(() => r(hit), 3000))]);
  })());
});
