/* The phone beside the product window. The two are one workspace, and they take turns: the phone answers a decision,
   the agent comes for the answer on the board, the board works on for a while, and the phone goes on with the next one.
   The visitor's first touch, scroll or key on the phone makes it theirs. Runs after hero.js, which puts the window up.
   window.__phone.state() is for checks. */
(function () {
  'use strict';
  var $ = function (id) { return document.getElementById(id); };
  var ph = $('ph'), duo = $('duo'), badge = $('hwN'), zk = window.__zk;
  if (!ph || !zk) return;

  var screen = document.createElement('div'), frame = document.createElement('iframe');
  screen.className = 'ph-in';
  frame.className = 'pane';
  frame.title = ph.getAttribute('data-frame-title');
  frame.src = ph.getAttribute('data-src');
  frame.setAttribute('scrolling', 'no');
  screen.appendChild(frame);
  ph.appendChild(screen);

  var wide = window.matchMedia('(min-width: 1001px)'), reduced = window.matchMedia('(prefers-reduced-motion: reduce)');
  var view = 'board', seen = false, taken = false, rounds = 0, state = 'wait';
  function mock(f) { try { return (f.contentWindow && f.contentWindow.__mock) || null; } catch (_) { return null; } }
  function wait(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }

  /* What happens in one of the two is told to the other. */
  window.addEventListener('message', function (e) {
    var m = e.data, fromWindow = e.source === zk.frame.contentWindow;
    if (!m || !m.zk || !(fromWindow || e.source === frame.contentWindow)) return;
    var other = mock(fromWindow ? frame : zk.frame);
    if (other) {
      if (m.zk === 'ask') other.ask(m.def, m.issue);
      else if (m.zk === 'answer') other.answer(m.id, m.a, m.val);
      else if (m.zk === 'undo') other.undo(m.id, m.val, m.pick);
    }
    // a while after a decision, another agent asks for one: the Inbox does not run dry
    if (m.zk === 'answer') setTimeout(function () { var k = mock(zk.frame); if (k) k.askNow(); }, 7000);
    if (m.zk === 'taken') taken = true;
    if (m.zk === 'view' && fromWindow) follow(m.view);
    setTimeout(count, 0);
  });

  /* The number on the headline's "decision inbox" is what waits now. */
  function count() {
    var n = zk.state().decisions;
    if (!badge || n == null || +badge.textContent === n) return;
    badge.textContent = n;
    badge.classList.toggle('off', !n);
    badge.classList.remove('pop'); void badge.offsetWidth; badge.classList.add('pop');
  }

  /* The window's own Inbox and Pulse need their full width: on a wide page the phone steps aside, out of reach. */
  function reach() { ph.inert = wide.matches && view !== 'board'; }
  function follow(next) {
    view = next;
    duo.classList.toggle('solo', view !== 'board');
    reach();
    var end = performance.now() + 700;   // the lines behind the window move with it
    requestAnimationFrame(function measure(t) { window.__contour.measure(); if (t < end) requestAnimationFrame(measure); });
  }
  wide.addEventListener('change', reach);

  /* The turns. */
  window.__phone = { state: function () { return { rounds: rounds, state: state, taken: taken, seen: seen, aside: duo.classList.contains('solo') }; } };
  new IntersectionObserver(function (es) { seen = es[0].isIntersecting; }, { threshold: .6 }).observe(ph);
  function ready() { return seen && !taken && !document.hidden && (view === 'board' || !wide.matches); }
  (async function () {
    while (!mock(frame) || !mock(zk.frame)) await wait(200);
    // no motion: the phone holds the first decision still, for the visitor to answer
    if (reduced.matches) { mock(frame).show(); state = 'still'; return; }
    while (!taken) {
      if (!ready()) { state = 'wait'; await wait(250); continue; }
      state = 'hold'; await mock(zk.frame).hold(true);
      state = 'play'; var done = await mock(frame).play();
      if (done) { rounds++; await wait(3500); }
      state = 'agent'; await mock(zk.frame).hold(false);
      state = 'rest'; await wait(done ? 4200 : 1500);
    }
    state = 'taken';
  })();
})();
