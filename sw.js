/* Guarda a página para abrir mesmo com internet limitada ou sem internet. O APK não é guardado aqui. */
var V='tunnelbox-site-v2',F=['/','/icon.svg','/icon-192.png','/manifest.webmanifest'];
self.addEventListener('install',function(e){e.waitUntil(caches.open(V).then(function(c){return c.addAll(F)}).then(function(){return self.skipWaiting()}))});
self.addEventListener('activate',function(e){e.waitUntil(caches.keys().then(function(k){return Promise.all(k.filter(function(n){return n!==V}).map(function(n){return caches.delete(n)}))}).then(function(){return self.clients.claim()}))});
self.addEventListener('fetch',function(e){
  var r=e.request,u=new URL(r.url);
  if(r.method!=='GET'||u.origin!==location.origin||u.pathname.indexOf('/dl/')===0)return;
  e.respondWith(fetch(r).then(function(res){var c=res.clone();caches.open(V).then(function(x){x.put(r,c)});return res}).catch(function(){return caches.match(r).then(function(m){return m||caches.match('/')})}));
});
