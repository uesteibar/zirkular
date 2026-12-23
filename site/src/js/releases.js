/* Which release each download button points at. One file for both sides: site/lib/releases.mjs runs
   pickApps at build time, and on the page it asks GitHub again, so a newer release shows without a deploy.
   GitHub's /releases/latest is no help: each app and the server have their own tags. */
(function () {
  'use strict';
  var REPO = 'uesteibar/zirkular';
  var API = 'https://api.github.com/repos/' + REPO + '/releases?per_page=100';
  var DOWNLOAD = 'https://github.com/' + REPO + '/releases/download/';
  var APPS = {
    android: { tag: 'android-v', asset: '.apk' },
    mac: { tag: 'desktop-v', asset: '-arm64.dmg' }
  };
  var VERSION = /^\d+\.\d+\.\d+$/;

  function newer(a, b) {
    var x = a.split('.'), y = b.split('.');
    for (var i = 0; i < 3; i++) if (+x[i] !== +y[i]) return +x[i] > +y[i];
    return false;
  }
  function download(release, suffix) {
    var assets = Array.isArray(release.assets) ? release.assets : [];
    for (var i = 0; i < assets.length; i++) {
      var a = assets[i] || {}, url = String(a.browser_download_url || '');
      if (String(a.name || '').endsWith(suffix) && url.indexOf(DOWNLOAD) === 0) return url;
    }
    return null;
  }
  /* The answer of the releases API -> { android?: {version, url}, mac?: {version, url} }. */
  function pickApps(list) {
    var found = {};
    (Array.isArray(list) ? list : []).forEach(function (r) {
      if (!r || r.draft || r.prerelease || typeof r.tag_name !== 'string') return;
      Object.keys(APPS).forEach(function (id) {
        var app = APPS[id];
        if (r.tag_name.indexOf(app.tag) !== 0) return;
        var version = r.tag_name.slice(app.tag.length), url = VERSION.test(version) ? download(r, app.asset) : null;
        if (url && (!found[id] || newer(version, found[id].version))) found[id] = { version: version, url: url };
      });
    });
    return found;
  }

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = { API: API, APPS: APPS, pickApps: pickApps };
    return;
  }

  // On the page. When anything fails, what the build wrote stays.
  window.addEventListener('load', function () {
    fetch(API).then(function (res) { return res.ok ? res.json() : []; }).then(function (list) {
      var apps = pickApps(list);
      Object.keys(apps).forEach(function (id) {
        var item = document.querySelector('[data-release="' + id + '"]');
        if (!item) return;
        var meta = item.querySelector('[data-meta]');
        item.querySelector('.app-cta').setAttribute('href', apps[id].url);
        meta.textContent = meta.getAttribute('data-meta').replace('{version}', apps[id].version);
      });
    }).catch(function () { /* offline or blocked: the built links stay */ });
  });
})();
