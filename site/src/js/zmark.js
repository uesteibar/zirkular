/* The app icon in the hero, and its spin.
   ZMark.mount(el, {src, label}) writes the icon into el and binds the spin.
   - The tile and its radial gradient are CSS and stay still. Only the render (tools/icon/render.png) turns: its own
     background is the same gradient and a radial gradient looks the same at any angle, so no seam shows.
   - Hover (mouse), tap (touch) or focus starts it. It speeds up, holds a steady turn, then lands on the next full
     turn along a curve that starts at the current speed: no snap, no overshoot. */
(function () {
  'use strict';
  var REDUCED = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)');
  var PERIOD = 360;     // the render has no symmetry: it rests only after a full turn
  var SPEED = 400;      // degrees per second at full spin
  var CAP = 2.4;        // seconds: keeps a long way home short

  function bind(el) {
    var img = el.querySelector('.zm-turn');
    var th = 0, w = 0;               // angle (deg), angular velocity (deg/s)
    var hot = false, rest = 0, raf = 0, last = 0, tapTimer = 0;
    var land = { p0: 0, m0: 0, D: 0, T: 1, t0: 0 };

    function draw() { img.style.transform = 'rotate(' + th.toFixed(3) + 'deg)'; }

    function frame(t) {
      var dt = Math.min(0.05, (t - last) / 1000 || 0.016); last = t;
      if (hot) {
        // approach full speed with a time constant of 0.32 s
        w += (SPEED - w) * (1 - Math.exp(-dt / 0.32));
        th += w * dt;
      } else {
        // glide to the rest angle on a cubic Hermite curve: it starts at the current speed and ends at zero
        var s = (t - land.t0) / (land.T * 1000);
        if (s >= 1) { th = rest % 360; rest = th; w = 0; draw(); raf = 0; return; }
        var s2 = s * s, s3 = s2 * s;
        th = land.p0 + (s3 - 2 * s2 + s) * land.m0 + (-2 * s3 + 3 * s2) * land.D;
        w = ((3 * s2 - 4 * s + 1) * land.m0 + (-6 * s2 + 6 * s) * land.D) / land.T;
      }
      draw();
      raf = requestAnimationFrame(frame);
    }
    function run() { if (!raf) { last = performance.now(); raf = requestAnimationFrame(frame); } }
    function settle(v0, minT) {
      // the first rest angle that leaves room to slow down without braking hard
      rest = Math.ceil((th + v0 * 0.22 - 1e-6) / PERIOD) * PERIOD;
      var D = rest - th;
      // T = 3D/v0 is the softest landing (the braking itself fades to zero). T stays between 2D/v0 and 3D/v0,
      // so the speed only falls and the angle never overshoots.
      var T = v0 > 1 ? Math.min(3 * D / v0, Math.max(CAP, 2 * D / v0)) : CAP;
      if (minT) T = Math.max(T, minT);
      land = { p0: th, m0: v0 * T, D: D, T: T, t0: performance.now() };
    }
    function start() {
      if (REDUCED && REDUCED.matches) return;
      hot = true; run();
    }
    function stop() {
      if (!hot) return;
      hot = false;
      settle(Math.max(w, 0));
      run();
    }
    function burst() { start(); clearTimeout(tapTimer); tapTimer = setTimeout(function () { tapTimer = 0; stop(); }, 1100); }
    el.addEventListener('pointerenter', function (e) { if (e.pointerType === 'mouse') { clearTimeout(tapTimer); tapTimer = 0; start(); } });
    el.addEventListener('pointerleave', function (e) { if (e.pointerType === 'mouse') stop(); });
    el.addEventListener('click', function () { if (!hot || tapTimer) burst(); });
    el.addEventListener('focus', function () { if (el.matches(':focus-visible')) burst(); });
    el.addEventListener('keydown', function (e) { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); burst(); } });
    return { state: function () { return { angle: th, velocity: w, spinning: hot, rest: rest }; } };
  }

  function mount(el, o) {
    var img = document.createElement('img');
    img.className = 'zm-turn'; img.src = o.src; img.alt = ''; img.draggable = false; img.decoding = 'async';
    var tile = document.createElement('span');
    tile.className = 'zm-icon'; tile.appendChild(img);
    el.classList.add('zmark');
    el.appendChild(tile);
    el.setAttribute('tabindex', '0');
    el.setAttribute('role', 'button');
    el.setAttribute('aria-label', o.label);
    return bind(el);
  }

  window.ZMark = { mount: mount };
})();
