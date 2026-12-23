/* The product window. A Mac-style window that holds a working mock of the Zirkular web app.
   ZkBoard.mount(host, {onView}) -> {el, frame, ready(), state(), open(view)}   (view: 'board' | 'inbox' | 'pulse')
   The app runs in an iframe (app/index.html) that loads the real app's stylesheet, so it looks like the app today
   and its phone layout follows the window's width, not the page's. The mock itself is app/mock.js.
   The host names the iframe page (data-src), its title (data-frame-title) and the window's title (data-title).
   onView runs each time the page inside the window changes, also when the visitor changes it there. */
(function () {
  'use strict';
  function mount(host, opts) {
    var win = document.createElement('div');
    win.className = 'zkw';
    win.innerHTML = '<div class="zkw-bar"><i></i><i></i><i></i><span class="zkw-title"></span></div>' +
      '<div class="zkw-app"><iframe class="zkw-frame" scrolling="no"></iframe></div>';
    win.querySelector('.zkw-title').textContent = host.getAttribute('data-title');
    var frame = win.querySelector('iframe'), visible = true;
    frame.title = host.getAttribute('data-frame-title');
    frame.src = host.getAttribute('data-src');
    host.appendChild(win);

    function mock() { try { return (frame.contentWindow && frame.contentWindow.__mock) || null; } catch (_) { return null; } }
    function setPhone() { win.classList.toggle('is-phone', host.clientWidth < 763); }
    setPhone();
    if (window.ResizeObserver) new ResizeObserver(setPhone).observe(host);

    // The members inside work only while the window shows.
    function pushVisible() { var m = mock(); if (m) m.setVisible(visible); }
    if (window.IntersectionObserver) {
      visible = false;
      new IntersectionObserver(function (es) { visible = es[0].isIntersecting; pushVisible(); }, { threshold: .15 }).observe(win);
    }
    frame.addEventListener('load', pushVisible);
    window.addEventListener('message', function (e) {
      if (e.source !== frame.contentWindow || !e.data || e.data.zk !== 'view') return;
      opts.onView(e.data.view);
    });

    var ctl = {
      el: win, frame: frame,
      ready: function () { return !!mock(); },
      state: function () { var m = mock(); var s = m ? m.state() : { loading: true }; s.visible = visible; return s; },
      open: function (view) { var m = mock(); if (m) m.open(view); }
    };
    window.__zk = ctl;
    return ctl;
  }

  window.ZkBoard = { mount: mount };
})();
