/* The line field.
   A ridgeline plot drawn by a WebGL1 fragment shader, in two passes:
   1. height pass: a small texture (canvas width x number of lines) holds the height of every line
      at every column (16 bit) and its slope. All the noise lives here, so it costs almost nothing.
   2. line pass: each pixel walks at most 16 lines, nearest first, and composites stroke over fill.
      That gives real hidden lines (near ridges cover far ones) with anti-aliased strokes,
      for one texture read per step and no noise per pixel.
   ZkField.mount(canvas, opts) -> { state(), setPointer(), destroy() } */
(function () {
  'use strict';

  var PREC = '#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n';
  var VS = 'attribute vec2 aP;void main(){gl_Position=vec4(aP,0.0,1.0);}';

  var FS_HEIGHT = PREC + `
uniform vec2 uTex;     // texture width, number of lines
uniform float uT;
uniform vec3 uWorld;   // world units across the width, across the depth, drift per second
uniform vec3 uEnv;     // valley floor, inner edge, outer edge (in |x - 0.5|)
uniform vec2 uShape;   // smoothstep window: keeps flats flat and lets peaks rise
uniform vec3 uPtr;     // pointer x (0..1), pointer depth (0..1), strength
uniform vec2 uSig;     // swell size: world units in x, depth units
uniform vec3 uAmp;     // amplitude in px at depth 0, its growth with depth, px per texel

vec2 hash2(vec2 p){
  vec3 p3 = fract(vec3(p.xyx) * vec3(.1031, .1030, .0973));
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.xx + p3.yz) * p3.zy) * 2.0 - 1.0;
}
float gn(vec2 p){
  vec2 i = floor(p), f = fract(p);
  vec2 w = f*f*f*(f*(f*6.0 - 15.0) + 10.0);
  float a = dot(hash2(i), f);
  float b = dot(hash2(i + vec2(1.0, 0.0)), f - vec2(1.0, 0.0));
  float c = dot(hash2(i + vec2(0.0, 1.0)), f - vec2(0.0, 1.0));
  float d = dot(hash2(i + vec2(1.0, 1.0)), f - vec2(1.0, 1.0));
  return mix(mix(a, b, w.x), mix(c, d, w.x), w.y);
}
float height(float x, float u){
  // the terrain drifts toward the viewer; three layers slide at their own slow speeds, so it also changes shape
  vec2 p = vec2(x * uWorld.x, u * uWorld.y - uT * uWorld.z);
  float broad = clamp(gn(p * 0.62 + vec2(uT * 0.011, 0.0)) * 0.95 + 0.5, 0.0, 1.0);
  float rn = gn(p * 1.3 + vec2(-uT * 0.017, 17.3)) * 1.7;
  float rid = clamp(1.0 - sqrt(rn * rn + 0.012), 0.0, 1.0); rid *= rid;   // ridged, with the crest rounded off
  float fine = gn(p * 3.3 + vec2(uT * 0.03, -41.0)) * 0.8 + 0.5;
  float m = broad * 0.60 + rid * (0.16 + 0.34 * broad) + fine * 0.07;
  m = smoothstep(uShape.x, uShape.y, m);
  m *= mix(uEnv.x, 1.0, smoothstep(uEnv.y, uEnv.z, abs(x - 0.5)));
  vec2 d = vec2((x - uPtr.x) * uWorld.x / uSig.x, (u - uPtr.y) / uSig.y);
  m += uPtr.z * exp(-dot(d, d));
  return m / pow(1.0 + m*m*m*m, 0.25);   // soft ceiling at 1
}
void main(){
  float x = gl_FragCoord.x / uTex.x;
  float u = gl_FragCoord.y / uTex.y;
  float h0 = height(x, u);
  float h1 = height(x + 1.0 / uTex.x, u);
  float slope = (h1 - h0) * (uAmp.x + uAmp.y * u) / uAmp.z;
  float v = clamp(h0, 0.0, 1.0) * 65535.0;
  float hi = floor(v / 256.0);
  float lo = floor(v - hi * 256.0);
  gl_FragColor = vec4(hi / 255.0, lo / 255.0, clamp(slope / 6.0 + 0.5, 0.0, 1.0), 1.0);
}`;

  var FS_LINES = PREC + `
uniform sampler2D uH;
uniform vec2 uRes;
uniform vec4 uGeo;    // lines, perspective (1 = even spacing), y of the first line, depth of the field in px
uniform float uK;     // peak height, in line spacings (at most 11: the loop below reaches 14 lines ahead)
uniform vec4 uLook;   // half width far, half width near (px), ink far, ink near
uniform float uFade;  // share of the far lines that fade in from nothing
uniform vec4 uBoxA;   // copy to keep clear: centre x, centre y, half width, half height (px); width < 0 = off
uniform vec4 uBoxB;
uniform vec4 uSkip;   // a box that something opaque covers (the product window): nothing is computed there
uniform float uSoft;  // px over which the lines come back around the copy
uniform vec3 uInk;

float boxD(vec2 p, vec4 b){ vec2 q = abs(p - b.xy) - b.zw; return length(max(q, 0.0)); }
float inBox(vec2 p, vec4 b){ vec2 q = abs(p - b.xy) - b.zw; return step(max(q.x, q.y), 0.0); }

void main(){
  float x = gl_FragCoord.x;
  float y = uRes.y - gl_FragCoord.y;
  float N = uGeo.x, a = uGeo.y;
  float cf = 1.0;
  if (uBoxA.z > 0.0) cf = min(cf, smoothstep(0.0, uSoft, boxD(vec2(x, y), uBoxA)));
  if (uBoxB.z > 0.0) cf = min(cf, smoothstep(0.0, uSoft, boxD(vec2(x, y), uBoxB)));
  if (uSkip.z > 0.0) cf *= 1.0 - inBox(vec2(x, y), uSkip);
  float ink = 0.0;
  if (cf > 0.004) {
    float q = max((y - uGeo.z) / uGeo.w, 0.0);
    float uu = a > 0.999 ? q : (-a + sqrt(a*a + 4.0*(1.0 - a)*q)) / (2.0*(1.0 - a));
    float i0 = floor(uu * N - 0.5);
    float occ = 0.0;
    for (int k = 0; k < 16; k++) {
      float i = i0 + 14.0 - float(k);
      if (i < 0.0 || i > N - 0.5) continue;
      float ui = (i + 0.5) / N;
      float base = uGeo.z + uGeo.w * (a*ui + (1.0 - a)*ui*ui);
      float sp = uGeo.w * (a + 2.0*(1.0 - a)*ui) / N;
      vec4 t = texture2D(uH, vec2(x / uRes.x, ui));
      float h = (t.r * 255.0 * 256.0 + t.g * 255.0) / 65535.0;
      float sl = (t.b - 0.5) * 6.0;
      float dy = y - (base - h * uK * sp);          // > 0 below the line
      float d = abs(dy) / sqrt(1.0 + sl*sl);        // distance to the line, slope corrected
      float hw = mix(uLook.x, uLook.y, ui);
      float stroke = clamp(hw + 0.5 - d, 0.0, 1.0);
      float inkI = mix(uLook.z, uLook.w, pow(ui, 0.75)) * (uFade > 0.0 ? smoothstep(0.0, uFade, ui) : 1.0);
      ink += (1.0 - occ) * stroke * inkI;
      float cover = max(clamp(dy + 0.5, 0.0, 1.0), stroke);
      occ += (1.0 - occ) * cover;
      if (occ > 0.995) break;
    }
  }
  gl_FragColor = vec4(mix(vec3(1.0), uInk, clamp(ink, 0.0, 1.0) * cf), 1.0);
}`;

  var REDUCED = window.matchMedia('(prefers-reduced-motion: reduce)');
  var PHONE = window.matchMedia('(max-width: 720px), (pointer: coarse)');
  var NO_GL = /[?&]nogl\b/.test(window.location.search);
  var HQ = /[?&]hq\b/.test(window.location.search);   // review flag: never lower the resolution (for captures on a software renderer)

  function clamp(v, a, b) { return v < a ? a : v > b ? b : v; }

  /* The same terrain in plain JS, for the 2D fallback (value noise, one still frame). */
  function h1(ix, iy) { var n = Math.sin(ix * 127.1 + iy * 311.7) * 43758.5453; return n - Math.floor(n); }
  function vn(x, y) {
    var ix = Math.floor(x), iy = Math.floor(y), fx = x - ix, fy = y - iy;
    var wx = fx * fx * (3 - 2 * fx), wy = fy * fy * (3 - 2 * fy);
    var a = h1(ix, iy), b = h1(ix + 1, iy), c = h1(ix, iy + 1), d = h1(ix + 1, iy + 1);
    return a + (b - a) * wx + (c - a) * wy + (a - b - c + d) * wx * wy;
  }
  function sstep(a, b, v) { var t = clamp((v - a) / (b - a), 0, 1); return t * t * (3 - 2 * t); }

  function mount(canvas, o) {
    o = o || {};
    var cfg = {
      lines: o.lines || 72,                 // or function (cssW, cssH)
      persp: o.persp == null ? 0.4 : o.persp,
      amp: Math.min(o.amp || 10, 11),
      top: o.top || function (h) { return h * 0.24; },   // y of the first (farthest) line, css px
      bottom: o.bottom == null ? 14 : o.bottom,           // css px below the nearest line
      feature: o.feature || function (w) { return clamp(w * 0.34, 230, 470); }, // css px per world unit
      depth: o.depth || 5.0,
      drift: o.drift == null ? 0.045 : o.drift,
      env: o.env || function () { return [1, 0, 0.01]; },
      shape: o.shape || [0.30, 0.92],
      look: o.look || [0.3, 0.55, 0.3, 0.95],            // half widths in css px, inks
      fade: o.fade == null ? 0.12 : o.fade,
      clear: o.clear || null,                             // function () -> [boxA, boxB] in css px, canvas space
      soft: o.soft || 100,
      swell: o.swell == null ? 0.55 : o.swell,
      sig: o.sig || [0.42, 0.11],
      t0: o.t0 == null ? 37 : o.t0
    };

    var gl = null, progH = null, progL = null, locH = {}, locL = {}, tex = null, fbo = null, buf = null;
    var W = 0, H = 0, cssW = 0, cssH = 0, dpr = 1, texW = 0, N = 72, y0 = 0, F = 1;
    var t = cfg.t0, last = 0, raf = 0, frames = 0, visible = false, dead = false, mode = 'none';
    var quality = 1, slowN = 0, slowSum = 0, slowHits = 0;
    var ptr = { x: 0.5, u: 0.6, s: 0, tx: 0.5, tu: 0.6, ts: 0, seen: false };

    function compile(type, src) {
      var s = gl.createShader(type); gl.shaderSource(s, src); gl.compileShader(s);
      if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s) || 'shader');
      return s;
    }
    function program(fs, names) {
      var p = gl.createProgram();
      gl.attachShader(p, compile(gl.VERTEX_SHADER, VS)); gl.attachShader(p, compile(gl.FRAGMENT_SHADER, fs));
      gl.bindAttribLocation(p, 0, 'aP'); gl.linkProgram(p);
      if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p) || 'link');
      var loc = {}; names.forEach(function (n) { loc[n] = gl.getUniformLocation(p, n); });
      return { p: p, loc: loc };
    }
    function initGL() {
      if (NO_GL) return false;
      try {
        gl = canvas.getContext('webgl', { antialias: false, alpha: false, depth: false, stencil: false, premultipliedAlpha: false, powerPreference: 'low-power' });
        if (!gl) return false;
        var a = program(FS_HEIGHT, ['uTex', 'uT', 'uWorld', 'uEnv', 'uShape', 'uPtr', 'uSig', 'uAmp']);
        var b = program(FS_LINES, ['uH', 'uRes', 'uGeo', 'uK', 'uLook', 'uFade', 'uBoxA', 'uBoxB', 'uSkip', 'uSoft', 'uInk']);
        progH = a.p; locH = a.loc; progL = b.p; locL = b.loc;
        buf = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, buf);
        gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
        gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
        tex = gl.createTexture(); fbo = gl.createFramebuffer(); texW = 0;
        gl.disable(gl.DEPTH_TEST); gl.disable(gl.BLEND);
        return true;
      } catch (err) {
        if (window.console) console.warn('zk field: WebGL not usable, drawing the still fallback.', err);
        gl = null; return false;
      }
    }

    function measure() {
      var r = canvas.getBoundingClientRect();
      cssW = Math.max(1, r.width); cssH = Math.max(1, r.height);
      dpr = Math.min(window.devicePixelRatio || 1, PHONE.matches ? 1.5 : 2);
      dpr = Math.max(Math.min(dpr, 1), dpr * quality);   // quality drops only when frames run late, never below 1x
      W = Math.max(2, Math.round(cssW * dpr)); H = Math.max(2, Math.round(cssH * dpr));
      N = Math.round(typeof cfg.lines === 'function' ? cfg.lines(cssW, cssH) : cfg.lines);
      y0 = cfg.top(cssH, cssW) * dpr;
      F = Math.max(10, (cssH - cfg.bottom) * dpr - y0);
      if (canvas.width !== W || canvas.height !== H) { canvas.width = W; canvas.height = H; }
    }
    function sizeGL() {
      var max = gl.getParameter(gl.MAX_TEXTURE_SIZE) || 2048;
      var w = Math.min(W, max);
      gl.bindTexture(gl.TEXTURE_2D, tex);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, w, N, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
      gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 0);
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      texW = w;
    }
    function box(b) { return b ? [b[0] * dpr, b[1] * dpr, b[2] * dpr, b[3] * dpr] : [0, 0, -1, -1]; }

    function drawGL() {
      var a = cfg.persp, env = cfg.env(cssW);
      var world = cssW / cfg.feature(cssW);
      var ampK = cfg.amp * F / N;
      gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
      gl.viewport(0, 0, texW, N);
      gl.useProgram(progH);
      gl.uniform2f(locH.uTex, texW, N);
      gl.uniform1f(locH.uT, t);
      gl.uniform3f(locH.uWorld, world, cfg.depth, cfg.drift);
      gl.uniform3f(locH.uEnv, env[0], env[1], env[2]);
      gl.uniform2f(locH.uShape, cfg.shape[0], cfg.shape[1]);
      gl.uniform3f(locH.uPtr, ptr.x, ptr.u, ptr.s * cfg.swell);
      gl.uniform2f(locH.uSig, cfg.sig[0], cfg.sig[1]);
      gl.uniform3f(locH.uAmp, ampK * a, ampK * 2 * (1 - a), W / texW);
      gl.drawArrays(gl.TRIANGLES, 0, 3);

      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      gl.viewport(0, 0, W, H);
      gl.useProgram(progL);
      gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, tex);
      gl.uniform1i(locL.uH, 0);
      gl.uniform2f(locL.uRes, W, H);
      gl.uniform4f(locL.uGeo, N, a, y0, F);
      gl.uniform1f(locL.uK, cfg.amp);
      gl.uniform4f(locL.uLook, cfg.look[0] * dpr, cfg.look[1] * dpr, cfg.look[2], cfg.look[3]);
      gl.uniform1f(locL.uFade, cfg.fade);
      var bx = cfg.clear ? cfg.clear() : null;
      var A = box(bx && bx[0]), B = box(bx && bx[1]), S = box(bx && bx[2]);
      gl.uniform4f(locL.uBoxA, A[0], A[1], A[2], A[3]);
      gl.uniform4f(locL.uBoxB, B[0], B[1], B[2], B[3]);
      gl.uniform4f(locL.uSkip, S[0], S[1], S[2], S[3]);
      gl.uniform1f(locL.uSoft, cfg.soft * dpr);
      gl.uniform3f(locL.uInk, 0.094, 0.094, 0.106);
      gl.drawArrays(gl.TRIANGLES, 0, 3);
    }

    /* 2D canvas fallback: the same plot, painted far to near (fill white, then stroke), one still frame. */
    function draw2D() {
      var c = canvas.getContext('2d'); if (!c) return;
      var a = cfg.persp, env = cfg.env(cssW), world = cssW / cfg.feature(cssW);
      var bx = cfg.clear ? cfg.clear() : null;
      c.setTransform(1, 0, 0, 1, 0, 0);
      c.fillStyle = '#fff'; c.fillRect(0, 0, W, H);
      var step = Math.max(2, Math.round(2 * dpr));
      for (var i = 0; i < N; i++) {
        var ui = (i + 0.5) / N;
        var base = y0 + F * (a * ui + (1 - a) * ui * ui), sp = F * (a + 2 * (1 - a) * ui) / N;
        c.beginPath();
        for (var x = -step; x <= W + step; x += step) {
          var xn = x / W, px = xn * world, pz = ui * cfg.depth - t * cfg.drift;
          var broad = vn(px * 0.62 + 3.1, pz * 0.62);
          var rid = 1 - Math.abs(2 * vn(px * 1.3 + 9.7, pz * 1.3 + 17.3) - 1); rid *= rid;
          var m = broad * 0.6 + rid * (0.16 + 0.34 * broad) + vn(px * 3.3, pz * 3.3 - 41) * 0.07;
          m = sstep(cfg.shape[0], cfg.shape[1], m) * (env[0] + (1 - env[0]) * sstep(env[1], env[2], Math.abs(xn - 0.5)));
          var y = base - Math.min(m, 1) * cfg.amp * sp;
          if (x === -step) c.moveTo(x, y); else c.lineTo(x, y);
        }
        c.lineTo(W + step, H + 4); c.lineTo(-step, H + 4); c.closePath();
        c.fillStyle = '#fff'; c.fill();
        var ink = (cfg.look[2] + (cfg.look[3] - cfg.look[2]) * Math.pow(ui, 0.75)) * (cfg.fade > 0 ? sstep(0, cfg.fade, ui) : 1);
        c.strokeStyle = 'rgba(24,24,27,' + ink.toFixed(3) + ')';
        c.lineWidth = (cfg.look[0] + (cfg.look[1] - cfg.look[0]) * ui) * 2 * dpr;
        c.stroke();
      }
      // keep the copy clear: soft white boxes
      (bx || []).slice(0, 2).forEach(function (b) {
        if (!b) return;
        var s = cfg.soft * dpr, x0 = (b[0] - b[2]) * dpr, y1 = (b[1] - b[3]) * dpr, w = b[2] * 2 * dpr, h = b[3] * 2 * dpr;
        c.save(); c.shadowColor = '#fff'; c.shadowBlur = s; c.fillStyle = '#fff';
        for (var k = 0; k < 3; k++) c.fillRect(x0 - s * 0.2, y1 - s * 0.2, w + s * 0.4, h + s * 0.4);
        c.restore();
      });
    }

    function draw() { if (mode === 'gl') drawGL(); else if (mode === '2d') draw2D(); frames++; }

    function frame(now) {
      raf = 0;
      if (dead || !shouldRun()) return;
      var raw = (now - last) / 1000 || 0.016, dt = Math.min(0.05, raw); last = now;
      t += dt;
      // guard for weak GPUs: three windows of 30 late frames in a row lower the buffer resolution one step
      if (!HQ && dpr > 1.01 && raw < 0.25) {
        slowSum += raw; slowN++;
        if (slowN >= 30) {
          slowHits = slowSum / slowN > 0.024 ? slowHits + 1 : 0; slowSum = 0; slowN = 0;
          if (slowHits >= 3) { slowHits = 0; quality = Math.max(0.5, quality * 0.8); resize(); }
        }
      }
      // the swell follows the pointer with a little lag, and sinks when the pointer leaves
      var k = 1 - Math.exp(-dt / 0.16), ks = 1 - Math.exp(-dt / (ptr.ts > ptr.s ? 0.35 : 0.9));
      ptr.x += (ptr.tx - ptr.x) * k; ptr.u += (ptr.tu - ptr.u) * k; ptr.s += (ptr.ts - ptr.s) * ks;
      draw();
      raf = requestAnimationFrame(frame);
    }
    function shouldRun() { return mode === 'gl' && visible && !document.hidden && !REDUCED.matches; }
    function kick() {
      if (dead) return;
      if (shouldRun()) { if (!raf) { last = performance.now(); raf = requestAnimationFrame(frame); } }
      else if (raf) { cancelAnimationFrame(raf); raf = 0; }
    }
    function still() { if (!dead && mode !== 'none' && !raf) draw(); }

    function resize() {
      if (dead) return;
      measure();
      if (mode === 'gl') sizeGL();
      if (!raf) draw();
    }

    function pointer(e) {
      if (!visible || mode !== 'gl' || REDUCED.matches) return;
      var r = canvas.getBoundingClientRect();
      var x = e.clientX - r.left, y = e.clientY - r.top;
      var inside = x >= 0 && x <= r.width && y >= -40 && y <= r.height + 40;
      if (!inside) { ptr.ts = 0; return; }
      var a = cfg.persp, q = clamp((y * dpr - y0) / F, 0, 1);
      var u = a > 0.999 ? q : (-a + Math.sqrt(a * a + 4 * (1 - a) * q)) / (2 * (1 - a));
      ptr.tx = x / r.width; ptr.tu = clamp(u + 3 / N, 0, 1.05); ptr.ts = 1;
      if (!ptr.seen) { ptr.seen = true; ptr.x = ptr.tx; ptr.u = ptr.tu; }
    }
    function pointerGone() { ptr.ts = 0; }
    function pointerUp(e) { if (e.pointerType !== 'mouse') ptr.ts = 0; }

    // start
    mode = initGL() ? 'gl' : (canvas.getContext('2d') ? '2d' : 'none');
    canvas.setAttribute('data-mode', mode);
    measure();
    if (mode === 'gl') sizeGL();
    draw();

    var ro = window.ResizeObserver ? new ResizeObserver(resize) : null;
    if (ro) ro.observe(canvas); else window.addEventListener('resize', resize);
    var io = null;
    if (window.IntersectionObserver) {
      io = new IntersectionObserver(function (es) { visible = es[es.length - 1].isIntersecting; if (!visible) { ptr.ts = 0; ptr.s = 0; } kick(); }, { threshold: 0 });
      io.observe(canvas);
    } else { visible = true; kick(); }
    function onVis() { kick(); }
    function onReduced() { kick(); still(); }
    document.addEventListener('visibilitychange', onVis);
    if (REDUCED.addEventListener) REDUCED.addEventListener('change', onReduced);
    window.addEventListener('pointermove', pointer, { passive: true });
    window.addEventListener('pointerdown', pointer, { passive: true });
    window.addEventListener('pointerup', pointerUp, { passive: true });
    window.addEventListener('pointercancel', pointerGone, { passive: true });
    document.documentElement.addEventListener('pointerleave', pointerGone);
    canvas.addEventListener('webglcontextlost', function (e) { e.preventDefault(); if (raf) { cancelAnimationFrame(raf); raf = 0; } mode = 'none'; });
    canvas.addEventListener('webglcontextrestored', function () { if (initGL()) { mode = 'gl'; measure(); sizeGL(); draw(); kick(); } });

    return {
      state: function () {
        return { mode: mode, running: !!raf, visible: visible, frames: frames, t: +t.toFixed(2), lines: N, w: W, h: H, dpr: +dpr.toFixed(2), quality: quality,
          pointer: { x: +ptr.x.toFixed(3), u: +ptr.u.toFixed(3), s: +ptr.s.toFixed(3) } };
      },
      redraw: function () { if (!raf) { measure(); draw(); } },
      destroy: function () {
        dead = true; if (raf) cancelAnimationFrame(raf);
        if (ro) ro.disconnect(); if (io) io.disconnect();
        document.removeEventListener('visibilitychange', onVis);
        window.removeEventListener('pointermove', pointer); window.removeEventListener('pointerdown', pointer);
      }
    };
  }

  window.ZkField = { mount: mount };
})();
