/* The landing page's script. The shader of the line field is in field.js.
   The markup holds every sentence; this script reads what it needs from there. */
(function () {
  'use strict';
  var $ = function (id) { return document.getElementById(id); };
  var api = { copied: 0, lastCopied: '' };
  window.__contour = api;

  /* 1. "Use it with": the agents as one sentence, and the mark of each one adrift around it.
         The marks drift slowly, lean a little toward the pointer, and answer their names. */
  (function () {
    var stage = $('withStage'), list = $('withList'), box = $('withTiles'), L = window.ZK_LOGOS || {};
    if (!stage || !list) return;
    var reduced = window.matchMedia('(prefers-reduced-motion: reduce)'), small = window.matchMedia('(max-width: 720px)');
    var names = [].slice.call(list.querySelectorAll('b'));
    // Where each mark rests. x: fraction of the width. t / b: px from the top / the bottom. m: fraction of the height.
    // s: size in px. r: tilt in degrees. The middle of the stage is the text: no mark rests there.
    var WIDE = [
      { x: .06, m: .30, s: 72, r: -6 }, { x: .24, t: 60, s: 60, r: 5 }, { x: .50, t: 38, s: 56, r: -4 }, { x: .745, t: 68, s: 64, r: 7 },
      { x: .94, m: .36, s: 66, r: -5 }, { x: .865, b: 70, s: 58, r: 6 }, { x: .50, b: 46, s: 60, r: -7 }, { x: .13, b: 76, s: 56, r: 4 }
    ];
    var NARROW = [
      { x: .10, t: 32, s: 46, r: -6 }, { x: .36, t: 78, s: 42, r: 5 }, { x: .61, t: 28, s: 40, r: -4 }, { x: .87, t: 72, s: 46, r: 7 },
      { x: .13, b: 66, s: 44, r: -5 }, { x: .39, b: 26, s: 40, r: 6 }, { x: .64, b: 72, s: 44, r: -7 }, { x: .88, b: 30, s: 40, r: 4 }
    ];
    var tiles = [];
    if (box) {
      box.innerHTML = names.map(function (b, i) {
        var d = L[b.getAttribute('data-mark')]; if (!d) return '';
        return '<span class="wt" data-a="' + i + '" style="--i:' + i + '"><span class="wt-in"><svg viewBox="0 0 24 24">' + d.map(function (p) { return '<path d="' + p + '"/>'; }).join('') + '</svg></span></span>';
      }).join('');
      tiles = [].slice.call(box.querySelectorAll('.wt')).map(function (el) {
        var i = +el.getAttribute('data-a');
        return { el: el, i: i, cx: 0, cy: 0, ox: 0, oy: 0, r: 0, p: i * 2.4 + 0.7, w: 0.42 + (i * 37 % 11) / 40 };
      });
    }
    var W = 0, H = 0, amp = 8;
    function layout() {
      var r = stage.getBoundingClientRect(), spec = small.matches ? NARROW : WIDE, k = small.matches ? 1 : Math.max(.62, Math.min(1, r.width / 1100));
      W = r.width; H = r.height; amp = small.matches ? 4.5 : 8;
      tiles.forEach(function (t) {
        var s = spec[t.i % spec.length], y = s.t != null ? s.t * k : s.b != null ? H - s.b * k : H * s.m;
        t.cx = W * s.x; t.cy = y; t.r = s.r;
        t.el.style.setProperty('--s', Math.round(s.s * k) + 'px');
        t.el.style.left = t.cx.toFixed(1) + 'px'; t.el.style.top = y.toFixed(1) + 'px';
      });
      draw(0);
    }
    var px = -1e4, py = -1e4, time = 0, last = 0, raf = 0, seen = false;
    function draw(dt) {
      var ease = dt ? 1 - Math.exp(-dt / 0.22) : 1;
      tiles.forEach(function (t) {
        var dx = px - t.cx, dy = py - t.cy, d = Math.hypot(dx, dy), R = 190, tx = 0, ty = 0;
        if (d < R && d > 0.5) { var pull = Math.min(d * 0.5, 13) * (1 - d / R); tx = dx / d * pull; ty = dy / d * pull; }   // it leans toward the pointer
        t.ox += (tx - t.ox) * ease; t.oy += (ty - t.oy) * ease;
        var x = t.ox + Math.sin(time * t.w + t.p) * amp, y = t.oy + Math.cos(time * t.w * 0.83 + t.p * 1.7) * amp * 0.8;
        t.el.style.transform = 'translate3d(' + x.toFixed(2) + 'px,' + y.toFixed(2) + 'px,0) rotate(' + (t.r + Math.sin(time * t.w * 0.6 + t.p) * 2.2).toFixed(2) + 'deg)';
      });
    }
    function frame(now) {
      raf = 0;
      var dt = Math.min(0.05, (now - last) / 1000 || 0.016); last = now; time += dt;
      draw(dt);
      go();
    }
    function go() { if (!raf && seen && !document.hidden && !reduced.matches) { if (!last) last = performance.now(); raf = requestAnimationFrame(function (n) { frame(n); }); } }
    function stop() { last = 0; }
    stage.addEventListener('pointermove', function (e) { if (e.pointerType === 'touch') return; var r = stage.getBoundingClientRect(); px = e.clientX - r.left; py = e.clientY - r.top; });
    stage.addEventListener('pointerleave', function () { px = py = -1e4; });
    // A name and its mark answer each other.
    var hot = -1, hotTimer = 0;
    function setHot(i) {
      hot = i;
      stage.classList.toggle('hot', i >= 0);
      names.forEach(function (b, n) { b.classList.toggle('on', n === i); });
      tiles.forEach(function (t) { t.el.classList.toggle('on', t.i === i); });
    }
    function wire(el, i) {
      el.addEventListener('pointerenter', function (e) { if (e.pointerType !== 'touch') setHot(i); });
      el.addEventListener('pointerleave', function (e) { if (e.pointerType !== 'touch' && hot === i) setHot(-1); });
      el.addEventListener('click', function () {            // touch: a tap lights the pair for a moment
        clearTimeout(hotTimer); setHot(i);
        hotTimer = setTimeout(function () { setHot(-1); }, 2200);
      });
    }
    names.forEach(function (b, i) { wire(b, i); });
    tiles.forEach(function (t) { wire(t.el, t.i); });
    layout();
    if (window.ResizeObserver) new ResizeObserver(layout).observe(stage); else window.addEventListener('resize', layout);
    if (document.fonts && document.fonts.ready) document.fonts.ready.then(layout);
    if (window.IntersectionObserver && box) {
      new IntersectionObserver(function (es) { seen = es[0].isIntersecting; if (seen) go(); else stop(); }).observe(stage);
      new IntersectionObserver(function (es, io) { if (es[0].isIntersecting) { box.classList.add('in'); io.disconnect(); } }, { threshold: .35 }).observe(stage);
    } else { seen = true; if (box) box.classList.add('in'); go(); }
    document.addEventListener('visibilitychange', function () { if (document.hidden) stop(); else go(); });
    api.agents = { state: function () { return { tiles: tiles.length, hot: hot, running: !!raf, shown: !!(box && box.classList.contains('in')), time: +time.toFixed(2),
      at: tiles.map(function (t) { var r = t.el.getBoundingClientRect(); return [Math.round(r.left + r.width / 2), Math.round(r.top + r.height / 2)]; }) }; } };
  })();

  /* 2. The app icon (the mark with its gradient), in the hero. */
  var heroZ = $('heroZ');
  if (window.ZMark && heroZ) api.heroMark = window.ZMark.mount(heroZ, { src: heroZ.getAttribute('data-icon'), label: heroZ.getAttribute('data-label') });

  /* 2b. The summit: contour rings round the hero icon, drawn as hairlines like the field.
         Near the icon they are almost circles (they echo the ring of the mark); further out they wander like terrain.
         A spin drags them round, the inner ones most, and sends one slow swell outward. */
  (function () {
    var cv = $('summit'), mark = api.heroMark, host = cv && cv.parentNode;
    if (!cv || !cv.getContext) return;
    var ctx = cv.getContext('2d'), reduced = window.matchMedia('(prefers-reduced-motion: reduce)');
    var N = 11, S = 0, dpr = 1, t = 0, last = 0, raf = 0, seen = true, twist = [], swell = 0, frames = 0;
    for (var i = 0; i < N; i++) twist.push(0);
    function size() {
      var w = cv.clientWidth; dpr = Math.min(2, window.devicePixelRatio || 1);
      if (!w) return;
      S = w; cv.width = Math.round(w * dpr); cv.height = Math.round(w * dpr);
    }
    function draw() {
      if (!S) return;
      var c = S / 2, tile = host.clientWidth / 2;
      var r0 = tile * 1.34, gap = tile * 0.3, rMax = Math.min(c - 2, r0 + gap * (N - 1));
      if (rMax <= 0) return;   // a full-size screenshot shrinks the page to a few pixels for a moment
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.clearRect(0, 0, S, S);
      ctx.lineWidth = 1;
      for (var i = 0; i < N; i++) {
        var f = i / (N - 1), R = r0 + gap * i;
        if (R > rMax) break;
        var wob = 0.007 + 0.085 * Math.pow(f, 1.6), ph = twist[i], a = 0.42 * Math.pow(1 - f, 1.6) + 0.035;
        ctx.beginPath();
        for (var k = 0; k <= 120; k++) {
          var th = k / 120 * Math.PI * 2;
          var n = Math.sin(3 * th + ph + i * 1.9 + t * 0.11) * 0.5 + Math.sin(5 * th - ph * 1.3 + i * 0.7 - t * 0.08) * 0.28 + Math.sin(2 * th + ph * 0.6 + i * 2.6 + t * 0.05) * 0.42;
          var r = R * (1 + wob * n) + swell * tile * 0.07 * Math.sin(i * 0.85 - t * 5.2);
          var x = c + Math.cos(th) * r, y = c + Math.sin(th) * r;
          if (k) ctx.lineTo(x, y); else ctx.moveTo(x, y);
        }
        ctx.closePath();
        ctx.strokeStyle = 'rgba(24,24,27,' + a.toFixed(3) + ')';
        ctx.stroke();
      }
      // The rings rise behind the headline like a dome: they fade out below the icon, and at the outer edge.
      ctx.globalCompositeOperation = 'destination-out';
      var g = ctx.createLinearGradient(0, c + tile * 1.05, 0, c + tile * 2.35);
      g.addColorStop(0, 'rgba(0,0,0,0)'); g.addColorStop(1, 'rgba(0,0,0,1)');
      ctx.fillStyle = g; ctx.fillRect(0, c + tile * 1.05, S, S);
      var e = ctx.createRadialGradient(c, c, rMax * 0.62, c, c, rMax);
      e.addColorStop(0, 'rgba(0,0,0,0)'); e.addColorStop(1, 'rgba(0,0,0,1)');
      ctx.fillStyle = e; ctx.fillRect(0, 0, S, S);
      ctx.globalCompositeOperation = 'source-over';
      frames++;
    }
    function frame(now) {
      raf = 0;
      var dt = Math.min(0.05, (now - last) / 1000 || 0.016); last = now;
      var v = mark ? mark.state().velocity : 0;           // degrees per second, 0 to about 400
      t += dt;
      for (var i = 0; i < N; i++) twist[i] += v * Math.PI / 180 * dt * (0.85 - 0.6 * i / (N - 1));
      swell += ((v > 20 ? Math.min(1, v / 380) : 0) - swell) * (1 - Math.exp(-dt / 0.5));
      draw();
      if (seen && !document.hidden && !reduced.matches) raf = requestAnimationFrame(frame);
    }
    function go() { if (!raf && seen && !document.hidden && !reduced.matches) { last = performance.now(); raf = requestAnimationFrame(frame); } }
    size(); draw();
    cv.classList.add('on');
    if (window.ResizeObserver) new ResizeObserver(function () { size(); draw(); }).observe(cv);
    if (window.IntersectionObserver) new IntersectionObserver(function (es) { seen = es[0].isIntersecting; go(); }).observe(cv);
    document.addEventListener('visibilitychange', go);
    go();
    api.summit = { state: function () { return { frames: frames, swell: +swell.toFixed(3), twist: +twist[0].toFixed(3), size: S, running: !!raf }; } };
  })();

  /* 3. The product window, and the features under it. A feature opens its page in the window, and so do the two
        names in the headline. The window tells us when the visitor changes the page inside it, so both follow. */
  (function () {
    var host = $('board'), feats = [].slice.call(document.querySelectorAll('.feat')), now = $('featNow');
    var words = [].slice.call(document.querySelectorAll('.hw'));
    function show(view) {
      var hit = feats.filter(function (b) { return b.getAttribute('data-view') === view; })[0];
      if (!hit) return;
      feats.forEach(function (b) { var on = b === hit; b.classList.toggle('on', on); b.setAttribute('aria-pressed', on ? 'true' : 'false'); });
      words.forEach(function (w) { w.classList.toggle('on', w.getAttribute('data-open') === view); });
      if (now) now.textContent = hit.querySelector('.feat-d').textContent;   // phones show the text of the open page only
      api.feature = view;
    }
    if (!window.ZkBoard || !host) return;
    var zk = window.ZkBoard.mount(host, { onView: show });
    show('board');
    function open(view) {
      if (zk.ready()) zk.open(view);
      else zk.frame.addEventListener('load', function () { zk.open(view); }, { once: true });
      show(view);
      // bring the window into view when most of it is off screen
      var r = zk.el.getBoundingClientRect(), vh = window.innerHeight;
      if (r.top < 8 || r.bottom - vh > r.height * 0.25) {
        var calm = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
        window.scrollTo({ top: window.scrollY + r.top - 16, behavior: calm ? 'auto' : 'smooth' });
      }
    }
    feats.forEach(function (b) { b.addEventListener('click', function () { open(b.getAttribute('data-view')); }); });
    words.forEach(function (w) { w.disabled = false; w.addEventListener('click', function () { open(w.getAttribute('data-open')); }); });
  })();

  /* 4. The line field in the hero. The copy is kept clear: two soft boxes, measured from the text itself. */
  var fieldEl = $('field'), boxes = null, hero = null;
  function tight(el) {
    var r = document.createRange(); r.selectNodeContents(el);
    var b = r.getBoundingClientRect();
    return b.width ? b : el.getBoundingClientRect();
  }
  function union(rects, pad, c) {
    var l = Infinity, t = Infinity, r = -Infinity, b = -Infinity;
    rects.forEach(function (q) { l = Math.min(l, q.left); t = Math.min(t, q.top); r = Math.max(r, q.right); b = Math.max(b, q.bottom); });
    return [(l + r) / 2 - c.left, (t + b) / 2 - c.top, (r - l) / 2 + pad[0], (b - t) / 2 + pad[1]];
  }
  function measureBoxes() {
    if (!fieldEl) return;
    var c = fieldEl.getBoundingClientRect();
    var h1 = document.querySelector('.hero h1'), z = $('heroZ'), cta = document.querySelector('.hero .cta'), oss = document.querySelector('.hero .oss');
    var sub = [].filter.call(document.querySelectorAll('.hero .sub'), function (e) { return e.offsetParent !== null; })[0];
    var phone = c.width < 720;
    boxes = [
      union([z.getBoundingClientRect(), tight(h1)], phone ? [0, 0] : [6, 0], c),
      union([sub ? tight(sub) : cta.getBoundingClientRect(), cta.getBoundingClientRect()].concat(oss ? [oss.getBoundingClientRect()] : []), phone ? [0, 4] : [10, 6], c)
    ];
    // the product window is opaque: the shader skips what it covers
    var win = document.querySelector('#board .zkw');
    if (win) { var wr = win.getBoundingClientRect(); if (wr.top < c.bottom) boxes.push(union([{ left: wr.left + 14, right: wr.right - 14, top: wr.top + 14, bottom: c.bottom + 40 }], [0, 0], c)); }
    if (hero) hero.redraw();
  }
  api.measure = measureBoxes;   // for a window that moves (js/phone.js)
  if (fieldEl && window.ZkField) {
    measureBoxes();
    hero = window.ZkField.mount(fieldEl, {
      lines: function (w) { return w < 720 ? 56 : 68; },
      persp: 0.5, amp: 11,
      top: function (h, w) { return h * (w < 720 ? 0.2 : 0.25); },
      bottom: 14,
      env: function (w) { return w < 720 ? [0.6, 0.04, 0.46] : [0.3, 0.07, 0.40]; },
      shape: [0.3, 0.8],
      clear: function () { return boxes; },
      soft: fieldEl.getBoundingClientRect().width < 720 ? 56 : 96,
      look: [0.3, 0.56, 0.3, 0.95], fade: 0.3, swell: 0.7
    });
    api.field = hero;
    requestAnimationFrame(function () { fieldEl.classList.add('on'); });
    // the copy moves 10 px while it enters and the fonts may land late: measure again
    setTimeout(measureBoxes, 1300);
    if (document.fonts && document.fonts.ready) document.fonts.ready.then(measureBoxes);
    if (window.ResizeObserver) new ResizeObserver(measureBoxes).observe(document.querySelector('.hero'));
    else window.addEventListener('resize', measureBoxes);
  }

  /* 5. Footer: the same field, seen only through the letters of the wordmark (the text is a lighten mask). */
  var wmEl = $('wmField');
  if (wmEl && window.ZkField) {
    // Inside letters the lines must stay legible: denser and calmer than in the hero, and calmer still on a phone,
    // where a stem is only about 10 px wide.
    var small = wmEl.getBoundingClientRect().width < 720;
    api.wordmark = window.ZkField.mount(wmEl, {
      lines: function (w, h) { return Math.max(26, Math.min(88, Math.round(h / (w < 720 ? 2.9 : 4.4)))); },
      persp: 1, amp: small ? 3.2 : 6.5,
      top: function () { return 3; }, bottom: 1,
      feature: function (w) { return w < 720 ? w * 0.5 : Math.min(340, w * 0.27); },
      depth: small ? 2.2 : 3.2, drift: 0.05,
      shape: [0.24, 0.9],
      look: small ? [0.38, 0.38, 0.96, 0.96] : [0.46, 0.46, 0.96, 0.96], fade: 0,
      swell: 0.9, sig: [0.5, 0.22], t0: 11
    });
  }

  /* 6. Section rules: one wavy hairline each, drawn once, moved by a CSS transform. */
  [].forEach.call(document.querySelectorAll('.rule'), function (el, n) {
    // one line taken from the field: flat for long stretches, with a few soft rises. Periodic in P, so the loop has no seam.
    var P = 1200, d = '', k = 2 * Math.PI / P;
    for (var x = 0; x <= 2 * P; x += 8) {
      var a = 0.5 + 0.5 * Math.sin(k * x + 0.4 + n * 1.7), b = 0.5 + 0.5 * Math.sin(2 * k * x + 1.9 + n * 2.3), c = 0.5 + 0.5 * Math.sin(3 * k * x + 4.4 + n);
      var h = Math.pow(a * (0.55 + 0.45 * b), 2.4) * 10.5 + c * c * a * 1.6;
      d += (x ? 'L' : 'M') + x + ' ' + (15.5 - h).toFixed(2);
    }
    el.innerHTML = '<svg viewBox="0 0 2400 18" width="2400" height="18" preserveAspectRatio="none" aria-hidden="true"><path d="' + d + '"/></svg>';
  });

  /* 6b. The apps: three screens. Each one shows the app where it lives on that system.
         Android: a home screen where a request from an agent arrives as a notification.
         macOS: a desktop whose dock grows under the pointer. Linux: tiled windows and a launcher that opens the app.
         The scenes are decoration (aria-hidden); the link of each one is the button under it. */
  (function () {
    var apps = [].slice.call(document.querySelectorAll('.app'));
    if (!apps.length) return;
    var reduced = window.matchMedia('(prefers-reduced-motion: reduce)'), hover = window.matchMedia('(hover: hover)');
    var ICON = '<span class="zm-icon"><img src="' + $('apps').getAttribute('data-icon') + '" alt="" draggable="false" decoding="async"></span>';
    var SEARCH = '<svg viewBox="0 0 24 24"><circle cx="11" cy="11" r="6.5"/><path d="m16 16 4 4"/></svg>';
    function gi(n) { return '<i class="gi' + (n ? ' g' + n : '') + '"></i>'; }
    function rep(n, f) { var o = ''; for (var i = 0; i < n; i++) o += f(i); return o; }

    // The wallpaper: contour lines of one hill, as hairlines. Drawn once per screen.
    function wall(seed) {
      var W = 600, H = 600, out = '', r = function (k) { var x = Math.sin(seed * 99.7 + k * 12.9898) * 43758.5453; return x - Math.floor(x); };
      var cx = W * (0.28 + 0.44 * r(1)), cx2 = W * (0.1 + 0.8 * r(2)), mid = 0.36 + 0.22 * r(3);
      for (var i = 0; i < 27; i++) {
        var f = i / 26, y0 = 26 + i * 23;
        var A = 78 * Math.exp(-Math.pow((f - mid) / 0.26, 2)), A2 = 30 * Math.exp(-Math.pow((f - mid - 0.34) / 0.16, 2)), d = '';
        for (var x = -20; x <= W + 20; x += 10) {
          var h = A * Math.exp(-Math.pow((x - cx - (f - 0.5) * 90) / (105 + 70 * f), 2)) + A2 * Math.exp(-Math.pow((x - cx2) / 88, 2)) + 2.6 * Math.sin(x * 0.019 + i * 1.3 + seed);
          d += (x < -19 ? 'M' : 'L') + x + ' ' + (y0 - h).toFixed(1);
        }
        out += '<path d="' + d + '" opacity="' + (0.4 + 0.6 * Math.exp(-Math.pow((f - mid) / 0.4, 2))).toFixed(2) + '"/>';
      }
      return '<svg class="wall" viewBox="0 0 ' + W + ' ' + H + '" preserveAspectRatio="xMidYMid slice">' + out + '</svg>';
    }
    // The app in small: a window with a sidebar and four columns of issues.
    function mini() {
      var cols = [2, 3, 1, 2], k = 0;
      return '<div class="mini"><div class="mini-bar"><i></i><i></i><i></i>' + ICON + '</div><div class="mini-body"><div class="mini-side"><u class="on"></u><u></u><u></u><u style="width:60%"></u></div>' +
        '<div class="mini-cols">' + cols.map(function (n) { return '<div class="mini-col"><u></u>' + rep(n, function () { return '<s' + (++k % 3 === 0 ? ' class="hu"' : '') + '></s>'; }) + '</div>'; }).join('') + '</div></div></div>';
    }
    function scene(name) { var a = document.querySelector('.app-' + name); return a ? a.querySelector('.scene') : null; }
    // run fn(true|false) when the screen enters or leaves the view
    function seen(el, fn) {
      if (!window.IntersectionObserver) { fn(true); return; }
      new IntersectionObserver(function (es) { fn(es[0].isIntersecting); }, { threshold: 0.35 }).observe(el);
    }
    var state = { note: 0, launched: 0, sweeps: 0, dock: [] };
    api.apps = { state: function () { return state; } };

    // the visitor's own time, on every screen
    var DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'], MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
    function clock() {
      var d = new Date(), h = d.getHours(), m = d.getMinutes(), t = (h < 10 ? '0' : '') + h + ':' + (m < 10 ? '0' : '') + m;
      [].forEach.call(document.querySelectorAll('[data-clock]'), function (el) {
        var k = el.getAttribute('data-clock');
        el.textContent = k === 'time' ? t : k === 'date' ? DAYS[d.getDay()] + ' ' + d.getDate() + ' ' + MONTHS[d.getMonth()] : DAYS[d.getDay()] + ', ' + MONTHS[d.getMonth()] + ' ' + d.getDate();
      });
    }

    /* Android */
    (function () {
      var sc = scene('android'); if (!sc) return;
      var notes = JSON.parse($('zkNotes').textContent);
      var SYS = '<svg viewBox="0 0 18 12"><path d="M0 9h3v3H0zM5 6h3v6H5zM10 3h3v9h-3zM15 0h3v12h-3z"/></svg><svg viewBox="0 0 16 12"><path d="M8 12 0 3.6a11.2 11.2 0 0 1 16 0z"/></svg><svg viewBox="0 0 22 12"><rect x="0" y="0" width="19" height="12" rx="3.2"/><rect x="20" y="3.6" width="2" height="4.8" rx="1"/></svg>';
      sc.innerHTML = wall(1) +
        '<div class="ph-status"><span data-clock="time">9:41</span><span class="ph-sys">' + SYS + '</span></div>' +
        '<div class="ph-clock lay"><span class="ph-date" data-clock="long">Wed, Dec 23</span><span class="ph-time" data-clock="time">9:41</span></div>' +
        '<div class="ph-notes" id="phNotes"></div>' +
        '<div class="ph-home"><div class="ph-dock">' + gi() + '<span class="ph-me">' + ICON + '<b class="badge off" id="phBadge">1</b></span>' + gi() + gi() + '</div>' +
        '<div class="ph-search glass">' + SEARCH + '<u></u></div></div>';
      var box = sc.querySelector('#phNotes'), badge = sc.querySelector('#phBadge'), at = 0, timer = 0, on = false;
      function card(n) {
        var el = document.createElement('div');
        el.className = 'ph-note glass in';
        el.innerHTML = ICON + '<span class="ph-note-t"><span class="ph-note-app">Zirkular \u00b7 now</span><b class="ph-note-h"></b><span class="ph-note-p"></span></span>';
        el.querySelector('.ph-note-h').textContent = n.from + ' \u00b7 ' + n.kind;
        el.querySelector('.ph-note-p').textContent = n.text;
        return el;
      }
      function push() {                      // a request arrives: it lands on top, the others step back
        [].forEach.call(box.children, function (c) { c.style.setProperty('--d', (+c.style.getPropertyValue('--d') || 0) + 1); c.classList.add('back'); });
        var el = card(notes[at]);
        box.insertBefore(el, box.firstChild);
        void el.offsetWidth; el.classList.remove('in');
        at++; state.note = at;
        badge.textContent = at; badge.classList.remove('off', 'pop'); void badge.offsetWidth; badge.classList.add('pop');
      }
      function clear() {                     // all answered: the stack leaves, the badge goes
        [].forEach.call(box.children, function (c) { c.classList.add('out'); });
        badge.classList.add('off');
        at = 0; state.note = 0;
        setTimeout(function () { box.innerHTML = ''; }, 700);
      }
      function step() {
        if (at < notes.length) { push(); timer = setTimeout(step, at < notes.length ? 2600 : 4800); }
        else { clear(); timer = setTimeout(step, 1900); }
      }
      if (!notes.length) return;
      if (reduced.matches) { notes.forEach(push); return; }
      seen(sc, function (v) {
        if (v && !on) { on = true; timer = setTimeout(step, 500); }
        else if (!v && on) { on = false; clearTimeout(timer); }
      });
    })();

    /* macOS */
    (function () {
      var sc = scene('mac'); if (!sc) return;
      var N = 7, ME = 2;
      sc.innerHTML = wall(2) +
        '<div class="mc-bar glass"><b>Zirkular</b><span>File</span><span>Edit</span><span class="hide-s">View</span><span class="hide-s">Window</span><i></i><span class="hide-s" data-clock="date">Wed 23 Dec</span><span data-clock="time">9:41</span></div>' +
        '<div class="mc-win lay">' + mini() + '</div>' +
        '<div class="mc-dock glass" id="dock">' + rep(N, function (i) {
          return i === ME ? '<span class="dk me">' + ICON + '<b class="badge">3</b></span>' : '<span class="dk">' + gi(i % 4) + '</span>';
        }) + '</div>';
      var dock = sc.querySelector('#dock'), items = [].slice.call(dock.querySelectorAll('.dk'));
      var b = 46, gap = 9, MAX = 1.72, SIG = 1.25;      // SIG: reach of the swell, in icons
      var px = 0, k = 0, kTo = 0, raf = 0, last = 0, auto = null, inside = false;
      function measure() { var cs = getComputedStyle(dock); b = parseFloat(cs.getPropertyValue('--b')) || 46; gap = parseFloat(cs.columnGap) || 9; MAX = b < 40 ? 1.5 : 1.72; }
      function centre(i) { return (i - (N - 1) / 2) * (b + gap); }   // x of icon i at rest, from the middle of the dock
      function draw() {
        state.dock = items.map(function (el, i) {
          var d = (px - centre(i)) / (b + gap), sc2 = 1 + (MAX - 1) * k * Math.exp(-d * d / (2 * SIG * SIG));
          var size = (b * sc2).toFixed(2) + 'px';
          el.style.width = size; el.style.height = size;
          return +sc2.toFixed(3);
        });
      }
      function frame(now) {
        raf = 0;
        var dt = Math.min(0.05, (now - last) / 1000 || 0.016); last = now;
        if (auto) {                                  // one pass of a ghost pointer: from the left end to the app, then away
          auto.t += dt;
          var p = Math.min(1, auto.t / 1.5), e = 1 - Math.pow(1 - p, 3);
          px = auto.from + (auto.to - auto.from) * e;
          kTo = auto.t < 2.1 ? 1 : 0;
          if (auto.t > 1.55 && !auto.hopped) { auto.hopped = true; hop(); }
          if (auto.t > 3) auto = null;
        }
        k += (kTo - k) * (1 - Math.exp(-dt / 0.11));
        if (Math.abs(kTo - k) < 0.002) k = kTo;
        draw();
        if (auto || k !== kTo || inside) raf = requestAnimationFrame(frame);
      }
      function go() { if (!raf) { last = performance.now(); raf = requestAnimationFrame(frame); } }
      function hop() { var me = items[ME]; me.classList.remove('hop'); void me.offsetWidth; me.classList.add('hop'); }
      function sweep() { if (reduced.matches || inside) return; measure(); state.sweeps++; auto = { t: 0, from: centre(0) - b, to: centre(ME), hopped: false }; go(); }
      var app = sc.parentNode;
      app.addEventListener('pointermove', function (e) {
        if (e.pointerType === 'touch') return;
        var r = sc.getBoundingClientRect(), dr = dock.getBoundingClientRect();
        if (!inside) { inside = true; measure(); }
        auto = null;
        px = e.clientX - (r.left + r.width / 2);
        // the dock answers when the pointer is near it, as on a desktop
        kTo = e.clientY > dr.top - b * 1.1 && e.clientY < r.bottom + 4 ? 1 : 0;
        go();
      });
      app.addEventListener('pointerleave', function () { inside = false; kTo = 0; go(); });
      measure();
      if (window.ResizeObserver) new ResizeObserver(function () { measure(); if (!raf) draw(); }).observe(sc);
      seen(sc, function (v) { if (v) setTimeout(sweep, 450); });
    })();

    /* Linux */
    (function () {
      var sc = scene('linux'); if (!sc) return;
      var WORD = 'zirk';
      sc.innerHTML = wall(3) +
        '<div class="lx-bar glass"><span class="lx-ws"><i class="on"></i><i></i><i></i><i></i></span><b data-clock="time">21:25</b><span class="lx-sys"><i></i><i></i></span></div>' +
        '<div class="lx-tiles lay" id="lxTiles"><div class="lx-pane lx-term"><span>$</span> zirkular serve --port 7790<u style="width:74%"></u><u style="width:52%"></u><u style="width:63%"></u><u style="width:38%"></u></div>' +
        '<div class="lx-pane lx-term"><span>$</span> just build<u style="width:66%"></u><u style="width:80%"></u><u style="width:44%"></u></div>' +
        '<div class="lx-pane zk">' + mini() + '</div></div>' +
        '<div class="lx-launch glass off" id="lxLaunch"><div class="lx-in">' + SEARCH + '<span id="lxTyped"></span><i class="lx-caret"></i></div>' +
        '<div class="lx-res"><div class="lx-row me">' + ICON + '<b>Zirkular</b><span>Application</span><kbd>\u21b5</kbd></div>' +
        '<div class="lx-row gh">' + gi(1) + '<u></u></div><div class="lx-row gh">' + gi(2) + '<u style="width:30%"></u></div></div></div>';
      var tiles = sc.querySelector('#lxTiles'), launch = sc.querySelector('#lxLaunch'), typed = sc.querySelector('#lxTyped'), row = sc.querySelector('.lx-row.me');
      var timers = [], on = false;
      function at(ms, fn) { timers.push(setTimeout(fn, ms)); }
      function stop() { timers.forEach(clearTimeout); timers = []; }
      function reset() { tiles.classList.remove('open'); launch.classList.remove('found'); launch.classList.add('off'); row.classList.remove('hit'); typed.textContent = ''; }
      function run() {
        stop(); reset();
        var t = 700;
        at(t, function () { launch.classList.remove('off'); });
        t += 650;
        WORD.split('').forEach(function (ch, i) {
          at(t + i * 150, function () { typed.textContent = WORD.slice(0, i + 1); if (i === 1) launch.classList.add('found'); });
        });
        t += WORD.length * 150 + 650;
        at(t, function () { row.classList.add('hit'); });                                   // Enter
        at(t + 260, function () { launch.classList.add('off'); });
        at(t + 420, function () { tiles.classList.add('open'); state.launched++; });        // the app takes its tile
        at(t + 6200, function () { tiles.classList.remove('open'); });
        at(t + 7400, run);
      }
      if (reduced.matches) { tiles.classList.add('open'); return; }
      seen(sc, function (v) { if (v && !on) { on = true; run(); } else if (!v && on) { on = false; stop(); } });
    })();

    clock(); setInterval(clock, 15000);

    // Depth: the wallpaper and the content shift a little, in opposite ways, with the pointer.
    apps.forEach(function (app) {
      var sc = app.querySelector('.scene'); if (!sc) return;
      app.addEventListener('pointermove', function (e) {
        if (e.pointerType === 'touch' || reduced.matches || !hover.matches) return;
        var r = sc.getBoundingClientRect();
        sc.style.setProperty('--px', (((e.clientX - r.left) / r.width - 0.5) * 2).toFixed(3));
        sc.style.setProperty('--py', (((e.clientY - r.top) / r.height - 0.5) * 2).toFixed(3));
      });
      app.addEventListener('pointerleave', function () { sc.style.setProperty('--px', 0); sc.style.setProperty('--py', 0); });
    });
  })();

  /* 7. Copy button of the self-host commands. */
  var btn = $('copyBtn'), code = [].map.call(document.querySelectorAll('#code .ln'), function (l) { return l.textContent; });
  if (btn && code.length) {
    var label = btn.querySelector('.copy-l'), idle = label.textContent, timer = 0;
    btn.hidden = false;
    var done = function (ok) {
      if (ok) { api.copied++; api.lastCopied = code.join('\n'); }
      btn.classList.toggle('done', ok);
      label.textContent = btn.getAttribute(ok ? 'data-copied' : 'data-failed');
      clearTimeout(timer);
      timer = setTimeout(function () { btn.classList.remove('done'); label.textContent = idle; }, 1800);
    };
    var legacy = function (text) {
      var ta = document.createElement('textarea');
      ta.value = text; ta.setAttribute('readonly', ''); ta.style.cssText = 'position:fixed;left:-9999px;top:0;opacity:0';
      document.body.appendChild(ta); ta.select();
      var ok = false; try { ok = document.execCommand('copy'); } catch (err) { ok = false; }
      ta.remove(); return ok;
    };
    btn.addEventListener('click', function () {
      var text = code.join('\n');
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(text).then(function () { done(true); }, function () { done(legacy(text)); });
      } else done(legacy(text));
    });
  }
})();
