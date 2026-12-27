/* A working mock of the Zirkular web app. It runs inside the product window (an iframe made by ../js/board.js).
   The markup and class names are those of the real app, so app.css (the real stylesheet) draws every screen:
   the sidebar, a project as a board (as a list on a phone), the Inbox and Pulse.
   The visitor drags issues (mouse: drag; touch: hold 170 ms, then drag), answers what the agents ask in the Inbox,
   and reads in Pulse what everyone did. Other members work at the same time as cursors with name tags.
   With ?pane=inbox it is the phone beside that window: the Inbox only, one workspace with the window, and a script
   that answers one decision after another until the visitor touches it.
   Everything is mock data and a script. window.__mock.state() is the readout for tests. */
(function () {
  'use strict';
  var AUTOPLAY = !/[?&]auto=0/.test(location.search);
  var EASE = 'cubic-bezier(.22,1,.36,1)';
  var REDUCED = window.matchMedia('(prefers-reduced-motion: reduce)');
  var MQ = window.matchMedia('(max-width: 760px)');
  var root = document.getElementById('root');
  var PANE = (/[?&]pane=(\w+)/.exec(location.search) || [])[1] || '';
  if (PANE) document.documentElement.setAttribute('data-pane', PANE);
  var SIDE_W = /[?&]slim=1/.test(location.search) ? 196 : 244;   // a narrower sidebar where the window has the phone beside it
  var KI = window.ZKI;

  // The page tells the other frame what happened here (../js/phone.js). What came from there is not sent back.
  var quiet = false;
  function tell(m) { if (quiet) return; try { if (window.parent !== window) window.parent.postMessage(m, '*'); } catch (_) {} }
  function hush(fn) { quiet = true; try { return fn(); } finally { quiet = false; } }

  function ic(n, cls) {
    var d = KI[n];
    return '<svg class="' + (cls == null ? 'i' : cls) + '" viewBox="' + d.vb + '"' +
      (d.s ? ' fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round"' : '') + ' aria-hidden="true">' + d.b + '</svg>';
  }
  var ST = { todo: ['Todo', 'stTodo'], in_progress: ['In progress', 'stProg'], in_review: ['In review', 'stRev'], done: ['Done', 'stDone'] };
  var ORDER = ['todo', 'in_progress', 'in_review', 'done'];
  var LIST_ORDER = ['in_review', 'in_progress', 'todo', 'done'];   // the order of the app's List layout
  function st(s) { return ic(ST[s][1], 'st'); }

  var AVATARS = JSON.parse(document.getElementById('zkAvatars').textContent);
  var MEM = {
    tenex: { name: 'Tenex', agent: true },
    scout: { name: 'Scout', agent: true },
    juno: { name: 'Juno', agent: true },
    maya: { name: 'Maya', ini: 'MA' },
    you: { name: 'You', ini: 'YO' }
  };
  function av(id, size) {
    var m = MEM[id], c = size ? ' ' + size : '';
    if (!m) return '<span class="av none' + c + '"></span>';
    // An agent shows its own picture, as an agent with an avatar image does in the app (class has-img).
    // The pictures are Grok Bots avatars (site/SOURCES.md). The page lists their addresses in #zkAvatars.
    return m.agent ? '<span class="av agent has-img' + c + '"><img src="' + AVATARS[id] + '" alt="" draggable="false"></span>' : '<span class="av' + c + '">' + m.ini + '</span>';
  }

  var EPICS = ['Web app', 'Agent API', 'Sync'];
  var SEED = [
    { k: 7, t: 'Issue list with keyboard navigation', s: 'todo', a: 'maya', e: 'Web app', l: ['design'] },
    { k: 9, t: 'MCP server on top of the REST API', s: 'todo', a: null, e: 'Agent API', l: ['backend'] },
    { k: 6, t: 'IndexedDB store and delta apply', s: 'todo', a: null, e: 'Web app', l: ['frontend'] },
    { k: 5, t: 'SSE endpoint that streams changes', s: 'in_progress', a: 'juno', e: 'Sync', l: ['backend'] },
    { k: 14, t: 'Answer Lena about the Android beta', s: 'in_progress', a: 'scout', e: null, l: ['support'] },
    { k: 16, t: 'Agent profile with name and avatar', s: 'in_progress', a: 'tenex', e: 'Web app', l: ['design'] },
    { k: 4, t: 'Email sign-in with invite links', s: 'in_review', a: 'tenex', e: null, l: ['backend'] },
    { k: 12, t: 'Change-log schema for history and sync', s: 'in_review', a: 'juno', e: 'Sync', l: ['backend'] },
    { k: 3, t: 'Board with drag and drop', s: 'done', a: 'maya', e: 'Web app', l: ['frontend'] },
    { k: 2, t: 'Projects, epics and labels', s: 'done', a: 'tenex', e: null, l: ['backend'] }
  ];
  // What waits for the visitor when the page opens. Each request belongs to one issue of the board.
  var REQS = [
    { id: 'r1', from: 'scout', k: 14, kind: 'draft', mins: 12,
      title: 'Reply to Lena about the Android beta',
      html: '<p>Lena asked when her team can try the Android app. This is my reply. Change what you like, then approve it.</p>',
      meta: [['To', 'lena@example.com'], ['Subject', 'Re: Android beta for our team']],
      draft: 'Hi Lena,\n\nThanks for asking. The Android app is ready for your team to try. The install link and a two-minute setup guide are below.\n\nIt talks only to your own server, so your issues stay on your network.\n\nBest,\nThe Zirkular team',
      yes: 'saved the draft in Gmail', no: 'dropped the draft' },
    { id: 'r2', from: 'tenex', k: 16, kind: 'variants', mins: 58,
      title: 'Which avatar should the new agent get?',
      html: '<p>I made three for the agent that joins next week. Pick one and I put it on its profile.</p>',
      options: [
        { id: 'capsule', label: 'Blue capsule', rec: true },
        { id: 'droplet', label: 'Grey droplet' },
        { id: 'circle', label: 'Amber circle' }
      ],
      yes: 'put the avatar on the profile' },
    { id: 'r3', from: 'juno', k: 12, kind: 'approval', mins: 126,
      title: 'Apply migration 0012 on the next deploy?',
      html: '<p>It adds one table, <code>change_log</code>, and fills it from the issue history: 1,204 rows in 0.8 s on a copy of production.</p><p>The rollback is tested. If you approve, it runs on the next deploy. If not, tell me what to change.</p>',
      yes: 'queued migration 0012 for the next deploy', no: 'left migration 0012 out' }
  ];
  // What an agent asks while the board runs.
  var ASKS = [
    { title: 'Rebase or merge?', text: 'main moved while I worked on this.', options: [['Rebase', 'Clean history. I run the tests again.'], ['Merge', 'Faster. One merge commit.']] },
    { title: 'Ship it behind a flag?', text: 'It works, but it changes what every member sees.', options: [['Behind a flag', 'You turn it on when you want.'], ['For everyone', 'No flag to remove later.']] },
    { title: 'Which one first?', text: 'I found a failing test that does not come from my change.', options: [['Fix the test first', 'I open a separate issue for it.'], ['Finish this issue', 'The test waits.']] }
  ];
  var MENTIONS = [
    { id: 'm1', from: 'tenex', k: 16, time: '1h', text: 'I built three avatars and asked @You which one to keep.' },
    { id: 'm2', from: 'maya', k: 7, time: '3h', text: '@You can you look at the focus ring before I merge?' }
  ];
  var POOL = [
    ['Inbox counter in the sidebar and tab bar', 'Web app', ['frontend']],
    ['Postgres storage adapter', 'Sync', ['backend']],
    ['Request types: question, choice, approval', 'Agent API', ['backend']],
    ['PWA manifest and install prompt', 'Web app', ['frontend']],
    ['Connect flow: one-time code', 'Agent API', ['backend']],
    ['Sub-issues, one level deep', null, ['backend']],
    ['Keyboard shortcut sheet', 'Web app', ['design']]
  ];
  var SAY = ['Tests green. Opening the PR.', 'Rebased on main.', 'Found the cause: a stale cursor.', 'Draft is ready for review.', 'Pushed the fix.'];
  var KIND = {
    draft: { label: 'Approve email', icon: 'mail' },
    approval: { label: 'Approve', icon: 'kApprove' },
    variants: { label: 'Pick a design', icon: 'kVariants' },
    choice: { label: 'Choose', icon: 'kChoose' }
  };

  function sleep(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }
  function rnd(a, b) { return a + Math.random() * (b - a); }
  function pick(arr) { return arr[Math.floor(Math.random() * arr.length)]; }
  function kick(el, cls) { if (!el) return; el.classList.remove(cls); void el.offsetWidth; el.classList.add(cls); }
  function esc(t) { return String(t).replace(/[&<>"]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; }); }
  function plural(n, one) { return n + ' ' + one + (n === 1 ? '' : 's'); }
  function hhmm(at) { var d = new Date(at), h = d.getHours(), m = d.getMinutes(); return (h < 10 ? '0' : '') + h + ':' + (m < 10 ? '0' : '') + m; }
  function shortAge(mins) { return mins < 1 ? 'now' : mins < 60 ? Math.round(mins) + 'm' : Math.round(mins / 60) + 'h'; }

  // Word diff for an edited draft: [[0 same | -1 removed | 1 added, token], ...]
  function diffWords(a, b) {
    var A = a.split(/(\s+)/).filter(Boolean), B = b.split(/(\s+)/).filter(Boolean), n = A.length, m = B.length, i, j, L = [];
    for (i = 0; i <= n; i++) L.push(new Uint16Array(m + 1));
    for (i = n - 1; i >= 0; i--) for (j = m - 1; j >= 0; j--) L[i][j] = A[i] === B[j] ? L[i + 1][j + 1] + 1 : Math.max(L[i + 1][j], L[i][j + 1]);
    var out = []; i = 0; j = 0;
    while (i < n && j < m) {
      if (A[i] === B[j]) { out.push([0, A[i]]); i++; j++; }
      else if (L[i + 1][j] >= L[i][j + 1]) out.push([-1, A[i++]]);
      else out.push([1, B[j++]]);
    }
    while (i < n) out.push([-1, A[i++]]);
    while (j < m) out.push([1, B[j++]]);
    return out;
  }
  // One change = one run of changed words; an unchanged word ends the run.
  function countChanges(d) {
    var n = 0, run = false;
    d.forEach(function (x) {
      if (x[0] !== 0) { if (!run) { n++; run = true; } }
      else if (!/^\s+$/.test(x[1])) run = false;
    });
    return n;
  }
  function diffHTML(d) {
    return d.map(function (x) { return x[0] === 0 ? '<span>' + esc(x[1]) + '</span>' : x[0] < 0 ? '<del>' + esc(x[1]) + '</del>' : '<ins>' + esc(x[1]) + '</ins>'; }).join('');
  }

  // ---------------------------------------------------------------- the shell
  function navA(v, icon, label, extra) {
    return '<a class="nav-item' + (extra ? ' has-count' : '') + '" data-v="' + v + '" role="button" tabindex="0">' + ic(icon) + '<span class="nav-label">' + label + '</span>' + (extra || '') + '</a>';
  }
  function inert(icon, label) { return '<a class="nav-item zk-inert">' + ic(icon) + '<span class="nav-label">' + label + '</span></a>'; }
  function sideHTML() {
    return '<aside class="side" aria-label="Navigation">' +
      '<div class="ws"><button class="ws-btn zk-inert" tabindex="-1"><span class="ws-chip">Z</span><span class="ws-name">Zirkular</span>' + ic('chevDown', 'i sm ws-caret') + '</button>' +
      '<div class="ws-acts"><button class="icon-btn ghost zk-inert" aria-label="New issue" tabindex="-1">' + ic('newIssue') + '</button></div></div>' +
      navA('inbox', 'inbox', 'Inbox', '<span class="end"><span class="count"></span></span>') +
      navA('pulse', 'pulse', 'Pulse') +
      inert('user', 'My issues') + inert('allProjects', 'All projects') +
      '<div class="side-sec"><a class="side-sec-link zk-inert">Projects</a><button class="icon-btn sec-add zk-inert" aria-label="New project" tabindex="-1">' + ic('plus', 'i sm') + '</button></div>' +
      '<div class="nav-row personal-row"><a class="nav-item zk-inert">' + ic('lock') + '<span class="nav-label nav-name">Personal</span></a></div>' +
      '<div class="side-div" role="separator"></div>' +
      '<div class="nav-row"><a class="nav-item" data-v="board" role="button" tabindex="0">' + ic('box') + '<span class="nav-label nav-name">Zirkular</span></a></div>' +
      '<div class="nav-row"><a class="nav-item zk-inert">' + ic('box') + '<span class="nav-label nav-name">Website</span></a></div>' +
      '<div class="side-sec"><span class="side-sec-label">Workspace</span></div>' +
      inert('members', 'Members') +
      '<div class="side-foot"><button class="nav-item account zk-inert" tabindex="-1">' + av('you') + '<span class="nav-label">You</span><span class="end">' + ic('chevDown', 'i sm') + '</span></button></div>' +
      '</aside>';
  }
  function tabHTML(v, icon, label, extra) {
    return '<a class="tab' + (v ? '' : ' zk-inert') + '"' + (v ? ' data-v="' + v + '" role="button" tabindex="0"' : '') + '>' + ic(icon) + (extra || '') + '<span>' + label + '</span></a>';
  }
  function tabbarHTML() {
    return '<nav class="tabbar" aria-label="Sections">' + tabHTML('inbox', 'inbox', 'Inbox', '<span class="count"></span>') + tabHTML('pulse', 'pulse', 'Pulse') +
      tabHTML('', 'user', 'My issues') + tabHTML('board', 'box', 'Projects') + tabHTML('', 'more', 'More') + '</nav>';
  }
  function viewHeadHTML() {
    return '<div class="view-head"><div class="tabs-scroll"><div class="ptabs" role="tablist"><button role="tab" aria-selected="true" class="on zk-inert" tabindex="-1">All issues</button>' +
      EPICS.map(function (e) { return '<button role="tab" aria-selected="false" class="zk-inert" tabindex="-1">' + e + '</button>'; }).join('') +
      '<button class="ptab-add zk-inert" aria-label="New epic" tabindex="-1">' + ic('plus', 'i sm') + '</button></div></div>' +
      '<div class="view-ctl"><button class="btn ghost view-btn zk-inert" aria-label="Filter" tabindex="-1">' + ic('filter', 'i sm') + '<span class="lbl">Filter</span></button>' +
      '<button class="btn ghost view-btn zk-inert" aria-label="Display" tabindex="-1">' + ic('display', 'i sm') + '<span class="lbl">Display</span></button></div></div>';
  }
  var TILES = '<span class="pu-tiles"><span class="pu-tile"><span class="pu-proj">' + ic('box') + '</span></span><span class="pu-tile"><span class="pu-proj">' + ic('box') + '</span></span><span class="pu-tile"><span class="pu-proj">' + ic('lock') + '</span></span></span>';

  root.innerHTML = '<div class="app" style="--side-w:' + SIDE_W + 'px">' + sideHTML() +
    '<main class="main" data-view="board"><header class="top"><nav class="crumb" aria-label="Breadcrumb"><span class="crumb-proj"><button class="crumb-ico zk-inert" tabindex="-1">' + ic('box', 'i sm') + '</button><b>Zirkular</b></span>' +
      '<button class="icon-btn ghost crumb-more zk-inert" aria-label="Project menu" tabindex="-1">' + ic('more') + '</button></nav>' +
      '<div class="right"><button class="btn show-m icon-only-m zk-inert" aria-label="New issue" tabindex="-1">' + ic('plus', 'i sm') + '<span class="lbl">New issue</span></button></div></header>' +
      '<div class="content boardc" id="zkBoard"></div></main>' +
    '<main class="main zk-off" data-view="inbox"><header class="top" id="zkInboxTop"></header><div class="content"><div class="inbox rq-inbox" id="zkInbox"><div class="ib-list rq-list" id="zkIbList"></div><div class="ib-detail" id="zkIbDetail"></div></div></div></main>' +
    '<main class="main zk-off" data-view="pulse"><header class="top"><nav class="crumb" aria-label="Breadcrumb"><b>Pulse</b></nav>' +
      '<div class="right"><button class="btn show-m icon-only-m zk-inert" aria-label="New issue" tabindex="-1">' + ic('plus', 'i sm') + '<span class="lbl">New issue</span></button><button class="icon-btn show-m zk-inert" aria-label="Search" tabindex="-1">' + ic('search') + '</button></div></header>' +
      '<div class="content"><div class="pu" id="zkPulse"></div></div></main>' +
    tabbarHTML() + '</div><div class="zk-curs" id="zkCurs"></div><div class="zk-layer" id="zkLayer"></div>';

  var mains = {};
  [].forEach.call(root.querySelectorAll('.main'), function (m) { mains[m.getAttribute('data-view')] = m; });
  var boardC = document.getElementById('zkBoard'), layer = document.getElementById('zkLayer'), curs = document.getElementById('zkCurs');
  var inboxEl = document.getElementById('zkInbox'), ibTop = document.getElementById('zkInboxTop'), ibList = document.getElementById('zkIbList'), ibDetail = document.getElementById('zkIbDetail');
  var pulseEl = document.getElementById('zkPulse');

  // ---------------------------------------------------------------- state
  var phone = MQ.matches, view = 'board', visible = true, dead = false;
  var lists = {}, issues = {}, addBtn = null;
  var folded = 5, nextKey = 19, poolAt = 0, nActions = 0, nUser = 0, lastDrag = 0;
  var reqs = [], selId = null, tab = 'decisions', ansOpen = false, hasSel = false, askAt = 0, reqN = 0, nAnswers = 0, countShown = -1;
  var receipt = null, receiptTimer = 0;
  var log = [], T0 = Date.now(), actors = [], sayAt = 0;

  // ---------------------------------------------------------------- the board
  var WAITM = '<span class="waiting-mark mine" title="An agent is waiting for your answer">' + ic('inbox') + '<span>Waiting</span></span>';
  function chips(d) {
    return (d.e ? '<button class="chip" tabindex="-1">' + ic('layers') + '<span>' + esc(d.e) + '</span></button>' : '') +
      d.l.map(function (x) { return '<button class="chip" tabindex="-1"><span class="dot"></span><span>' + esc(x) + '</span></button>'; }).join('');
  }
  function itemHTML(d) {
    if (phone) {
      return '<span class="key">ZIR-' + d.k + '</span><button class="hit st-btn" tabindex="-1">' + st(d.s) + '</button>' +
        '<span class="r-title"><span class="r-text">' + esc(d.t) + '</span>' + (d.w ? WAITM : '') + '</span>' +
        '<span class="r-meta">' + chips(d) + '</span><button class="hit av-btn" tabindex="-1">' + av(d.a) + '</button><span class="time">' + d.day + '</span>';
    }
    return '<div class="k-top"><span class="key">ZIR-' + d.k + '</span><button class="hit av-btn" tabindex="-1">' + av(d.a) + '</button></div>' +
      '<div class="k-main"><button class="hit st-btn" tabindex="-1">' + st(d.s) + '</button><div class="k-title">' + esc(d.t) + '</div></div>' +
      '<div class="k-meta">' + (d.w ? WAITM : '') + chips(d) + '</div>';
  }
  function makeItem(d) {
    var el = document.createElement('div');
    el.className = (phone ? 'row' : 'kcard') + ' zk-it';
    el.setAttribute('role', 'link');
    el._d = d; d.el = el;
    el.innerHTML = itemHTML(d);
    return el;
  }
  function newIssue(o) {
    var d = { k: o.k, t: o.t, s: o.s, a: o.a || null, e: o.e || null, l: o.l || [], w: false, day: o.day || 'Dec 23', el: null };
    issues[d.k] = d;
    return d;
  }
  function items(s) {
    return lists[s] ? [].filter.call(lists[s].children, function (e) { return e.classList.contains('zk-it') && !e._gone; }) : [];
  }
  function allItems() { return [].slice.call(document.querySelectorAll('.zk-it')); }

  // Lay the project out: the Board layout on a desktop, the List layout on a phone (both are layouts of the real app).
  function renderBoard(first) {
    var ord = {};
    ORDER.forEach(function (s) {
      ord[s] = first ? SEED.filter(function (x) { return x.s === s; }).map(newIssue) : items(s).map(function (e) { return e._d; });
    });
    phone = MQ.matches;
    boardC.className = phone ? 'content' : 'content boardc';
    if (phone) {
      boardC.innerHTML = viewHeadHTML() + LIST_ORDER.map(function (s) {
        return '<section class="lgroup" data-status="' + s + '"><div class="group-h"><span class="group-fold">' + ic('chevRight', 'i sm chev open') + st(s) + ST[s][0] + '<span class="n"></span></span>' +
          '<button class="icon-btn group-add zk-inert" data-add="' + s + '" tabindex="-1">' + ic('plus', 'i sm') + '</button></div>' +
          '<div class="lrows" data-status="' + s + '" style="--keyw:calc(6ch + 2px)"></div></section>';
      }).join('');
    } else {
      boardC.innerHTML = viewHeadHTML() + '<div class="board"><div class="bgrid single" style="grid-template-columns:repeat(4,minmax(var(--colmin),var(--colmax)));min-width:calc(4 * var(--colmin) + 3 * var(--colgap) + 2 * var(--pad))">' +
        ORDER.map(function (s) {
          return '<div class="kh" data-kh="' + s + '">' + st(s) + '<span>' + ST[s][0] + '</span><span class="n"></span><button class="icon-btn zk-inert" data-add="' + s + '" tabindex="-1">' + ic('plus', 'i sm') + '</button></div>';
        }).join('') +
        ORDER.map(function (s) { return '<div class="kcell" data-status="' + s + '"></div>'; }).join('') + '</div></div>';
    }
    ORDER.forEach(function (s) {
      lists[s] = boardC.querySelector((phone ? '.lrows' : '.kcell') + '[data-status="' + s + '"]');
      ord[s].forEach(function (d) { lists[s].appendChild(makeItem(d)); });
    });
    addBtn = boardC.querySelector('[data-add="todo"]');
    refresh(false);
  }
  function countEl(s) { return phone ? lists[s].parentNode.querySelector('.n') : boardC.querySelector('[data-kh="' + s + '"] .n'); }
  function refresh(fold) {
    if (fold) {
      var dc = items('done');
      while (dc.length > 2) {
        var last = dc.pop();
        last._gone = true; folded++;
        last.classList.add('zk-out');
        (function (el) { setTimeout(function () { flip(function () { el.remove(); }); refresh(false); }, 260); })(last);
      }
    }
    ORDER.forEach(function (s) {
      var n = [].filter.call(lists[s].children, function (e) { return !e._gone; }).length + (s === 'done' ? folded : 0);
      countEl(s).textContent = n;
    });
    lists.done.setAttribute('data-more', folded + ' more');
    syncCount();
    pulseSoon();
  }
  function flip(fn) {
    var els = allItems().filter(function (e) { return !e._drag; });
    var first = els.map(function (e) { return e.getBoundingClientRect(); });
    fn();
    if (REDUCED.matches) return;
    els.forEach(function (e, i) {
      if (!e.isConnected || !e.animate) return;
      var r = e.getBoundingClientRect(), dx = first[i].left - r.left, dy = first[i].top - r.top;
      if (Math.abs(dx) > .5 || Math.abs(dy) > .5) e.animate([{ transform: 'translate(' + dx + 'px,' + dy + 'px)' }, { transform: 'none' }], { duration: 240, easing: EASE });
    });
  }

  // ---- drag engine (shared by the visitor and by the scripted cursors). Coordinates are those of this window.
  function place(d) { d.el.style.transform = 'translate3d(' + d.x.toFixed(1) + 'px,' + d.y.toFixed(1) + 'px,0) rotate(' + d.rot + 'deg)'; }
  function startDrag(el, who, px, py) {
    if (el._drag || el._gone || !el.isConnected) return null;
    var r = el.getBoundingClientRect();
    var ph = document.createElement('div');
    ph.className = 'zk-ph'; ph.style.height = r.height + 'px';
    el.parentNode.insertBefore(ph, el);
    layer.appendChild(el);
    el.classList.add('zk-drag');
    el.style.width = r.width + 'px';
    var d = { el: el, ph: ph, who: who, gx: px - r.left, gy: py - r.top, x: r.left, y: r.top, rot: 0, swap: 0 };
    place(d);
    el._drag = d;
    return d;
  }
  function zone(s) { return (phone ? lists[s].parentNode : lists[s]).getBoundingClientRect(); }
  function listAt(px, py) {
    // Board: inside a column's width that column wins. List: the group under the pointer wins. Else the nearest one.
    var best = null, bd = Infinity;
    ORDER.forEach(function (s) {
      var r = zone(s);
      var inX = px >= r.left && px <= r.right;
      var dx = inX ? 0 : Math.min(Math.abs(px - r.left), Math.abs(px - r.right));
      var dy = Math.max(r.top - py, 0, py - r.bottom);
      var dd = dx * dx + dy * dy * (!phone && inX ? 0.01 : 1);
      if (dd < bd) { bd = dd; best = lists[s]; }
    });
    return best;
  }
  function moveDrag(d, px, py, force) {
    d.x = px - d.gx; d.y = py - d.gy; d.rot = phone ? 0.6 : 1.6; place(d);
    var now = performance.now();
    if (!force && now - d.swap < 130) return; // let the neighbours finish moving before the next swap
    var list = listAt(px, py);
    if (!list) return;
    var before = null, kids = list.children;
    for (var i = 0; i < kids.length; i++) {
      if (kids[i] === d.ph || kids[i]._gone) continue;
      var r = kids[i].getBoundingClientRect();
      if (py < r.top + r.height / 2) { before = kids[i]; break; }
    }
    if (d.ph.parentNode === list && (d.ph.nextSibling === before || d.ph === before)) return;
    d.swap = now;
    flip(function () { list.insertBefore(d.ph, before); });
    refresh(false);
  }
  function setStatus(el, s, who) {
    var d = el._d, was = d.s;
    d.s = s;
    el.querySelector('.st-btn').innerHTML = st(s);
    if (was === 'done') log = log.filter(function (e) { return !(e.kind === 'finished' && e.k === d.k); });
    note(who, 'moved', d.k);
    if (s === 'done') note(d.a || who, 'finished', d.k);
  }
  function setAssignee(el, id) {
    if (el._d.a === id) return;
    el._d.a = id;
    var b = el.querySelector('.av-btn');
    b.innerHTML = av(id);
    b.firstChild.classList.add('zk-swap');
  }
  function endDrag(d, cb) {
    var r = d.ph.getBoundingClientRect();
    d.x = r.left; d.y = r.top; d.rot = 0;
    d.el.style.transition = 'transform .22s ' + EASE + ', box-shadow .15s';
    place(d);
    setTimeout(function () {
      var el = d.el;
      el.style.transition = ''; el.style.transform = ''; el.style.width = '';
      el.classList.remove('zk-drag');
      d.ph.parentNode.insertBefore(el, d.ph); d.ph.remove();
      el._drag = null;
      var s = el.parentNode.getAttribute('data-status'), changed = s !== el._d.s;
      if (changed) { setStatus(el, s, d.who); kick(el, 'zk-flash'); }
      refresh(true);
      if (view === 'inbox') renderInbox();
      if (cb) cb(changed);
    }, REDUCED.matches ? 0 : 230);
  }

  // ---- the visitor: mouse
  var mine = null, pend = null;
  mains.board.addEventListener('pointerdown', function (e) {
    if (e.pointerType === 'touch' || e.button !== 0) return;
    var el = e.target.closest && e.target.closest('.zk-it');
    if (!el || el._drag) return;
    pend = { el: el, x: e.clientX, y: e.clientY, id: e.pointerId };
    e.preventDefault();
  });
  window.addEventListener('pointermove', function (e) {
    if (e.pointerType === 'touch') return;
    if (pend && !mine) {
      if (Math.hypot(e.clientX - pend.x, e.clientY - pend.y) < 4) return;
      mine = startDrag(pend.el, 'you', pend.x, pend.y);
      // keep the pointer when it leaves this window: the release must still reach us
      if (mine) { try { root.setPointerCapture(pend.id); } catch (_) {} document.body.classList.add('dragging'); }
      pend = null;
    }
    if (mine) moveDrag(mine, e.clientX, e.clientY);
  });
  function drop() {
    pend = null;
    if (!mine) return;
    var d = mine; mine = null; lastDrag = performance.now();
    document.body.classList.remove('dragging');
    endDrag(d, function (changed) { if (changed) nUser++; });
  }
  window.addEventListener('pointerup', function (e) { if (e.pointerType !== 'touch') drop(); });
  window.addEventListener('pointercancel', function (e) { if (e.pointerType !== 'touch') drop(); });
  window.addEventListener('blur', drop);

  // ---- the visitor: touch (hold, then drag; a quick swipe still scrolls)
  var tPend = null, tHold = 0;
  mains.board.addEventListener('touchstart', function (e) {
    if (e.touches.length !== 1 || mine) return;
    var el = e.target.closest && e.target.closest('.zk-it');
    if (!el || el._drag) return;
    var t = e.touches[0];
    tPend = { el: el, x: t.clientX, y: t.clientY };
    clearTimeout(tHold);
    tHold = setTimeout(function () {
      if (!tPend) return;
      var p = tPend; tPend = null;
      mine = startDrag(p.el, 'you', p.x, p.y);
      // Chrome logs an error for a vibration before the first tap in this frame, so ask only after one.
      var tapped = !navigator.userActivation || navigator.userActivation.hasBeenActive;
      if (mine && navigator.vibrate && tapped) { try { navigator.vibrate(8); } catch (_) {} }
    }, 170);
  }, { passive: true });
  // The dragged item moves to the drag layer, and its touch events go with it: listen on the document.
  document.addEventListener('touchmove', function (e) {
    var t = e.touches[0];
    if (tPend) {
      if (Math.hypot(t.clientX - tPend.x, t.clientY - tPend.y) > 8) { tPend = null; clearTimeout(tHold); }
      return;
    }
    if (mine) { if (e.cancelable) e.preventDefault(); moveDrag(mine, t.clientX, t.clientY); }
  }, { passive: false });
  function tEnd() { tPend = null; clearTimeout(tHold); drop(); }
  document.addEventListener('touchend', tEnd);
  document.addEventListener('touchcancel', tEnd);
  mains.board.addEventListener('contextmenu', function (e) { e.preventDefault(); });

  // ---- the other members: cursors that work at the same time
  var ARROW = 'M2 2v14.6l4.1-3.9 2.8 6.4 2.6-1.1-2.8-6.3h5.7z';
  function Actor(id, fx, fy) {
    var m = MEM[id], el = document.createElement('div');
    el.className = 'zk-cur ' + (m.agent ? 'ag' : 'hu');
    el.innerHTML = '<svg class="zk-arrow" viewBox="0 0 18 20" aria-hidden="true"><path d="' + ARROW + '" fill="' + (m.agent ? '#18181b' : '#fff') +
      '" stroke="' + (m.agent ? '#fff' : '#18181b') + '" stroke-width="1.3" stroke-linejoin="round"/></svg><span class="zk-tag">' + av(id) + m.name + '</span>';
    curs.appendChild(el);
    var r = boardC.getBoundingClientRect(), o = origin();
    this.id = id; this.m = m; this.el = el; this.busy = false;
    this.x = r.left - o.x + r.width * fx; this.y = r.top - o.y + r.height * fy;
    this.put();
  }
  Actor.prototype.put = function () { this.el.style.transform = 'translate3d(' + this.x.toFixed(1) + 'px,' + this.y.toFixed(1) + 'px,0)'; };
  // The cursor layer's own corner: actors keep their place in the layer, the drag engine works in window coordinates.
  function origin() { var c = curs.getBoundingClientRect(); return { x: c.left, y: c.top }; }
  function pt(el, fx, fy) {
    var o = origin(), r = el.getBoundingClientRect();
    return { x: r.left - o.x + r.width * fx, y: r.top - o.y + r.height * fy };
  }
  function glide(a, x, y, dur, onFrame) {
    return new Promise(function (res) {
      var x0 = a.x, y0 = a.y, dx = x - x0, dy = y - y0, len = Math.hypot(dx, dy) || 1;
      var bend = (Math.random() - .5) * Math.min(70, len * .3);
      var cx = x0 + dx / 2 - dy / len * bend, cy = y0 + dy / 2 + dx / len * bend;
      if (dur == null) dur = Math.max(480, Math.min(1150, len * 2.8));
      var t0 = performance.now();
      function f(t) {
        if (dead) return res();
        var p = Math.min(1, (t - t0) / dur), e = p < .5 ? 4 * p * p * p : 1 - Math.pow(-2 * p + 2, 3) / 2, u = 1 - e;
        a.x = u * u * x0 + 2 * u * e * cx + e * e * x; a.y = u * u * y0 + 2 * u * e * cy + e * e * y;
        a.put();
        if (onFrame) onFrame();
        if (p < 1) requestAnimationFrame(f); else res();
      }
      requestAnimationFrame(f);
    });
  }
  function click(a) {
    a.el.classList.add('down');
    var ring = document.createElement('span'); ring.className = 'zk-ring'; a.el.appendChild(ring);
    setTimeout(function () { a.el.classList.remove('down'); }, 130);
    setTimeout(function () { ring.remove(); }, 460);
    return sleep(150);
  }
  function say(a, text) {
    var old = a.el.querySelector('.zk-say'); if (old) old.remove();
    var s = document.createElement('span'); s.className = 'zk-say' + (a.x > curs.clientWidth - 230 ? ' left' : ''); s.textContent = text; a.el.appendChild(s);
    setTimeout(function () { s.classList.add('out'); }, 1900);
    setTimeout(function () { s.remove(); }, 2250);
  }
  function free(el) { return el && el.isConnected && !el._drag && !el._gone; }
  // On a phone the list scrolls inside the window: an actor works only on what shows.
  function shows(el, pad) {
    var c = curs.getBoundingClientRect(), r = el.getBoundingClientRect();
    return r.top >= c.top + (pad || 0) && r.bottom <= c.bottom - (pad || 0) && r.height > 0;
  }
  function landing(s) { var r = lists[s].getBoundingClientRect(), c = curs.getBoundingClientRect(); return r.top + 20 >= c.top && r.top + 20 <= c.bottom - 30; }
  async function reach(a, el, fx, fy) {
    el._res = a.id;
    var p = pt(el, fx, fy);
    await glide(a, p.x, p.y);
    if (free(el)) { p = pt(el, fx, fy); if (Math.hypot(p.x - a.x, p.y - a.y) > 5) await glide(a, p.x, p.y, 240); }
    el._res = null;
    return free(el) && shows(el);
  }
  async function actMove(a, el, to) {
    if (!(await reach(a, el, .55, .5))) return;
    var o = origin();
    var d = startDrag(el, a.id, a.x + o.x, a.y + o.y);
    if (!d) return;
    a.el.classList.add('down');
    await sleep(150);
    var r = lists[to].getBoundingClientRect(); o = origin();
    var tx = r.left - o.x + r.width * .55, ty = r.top - o.y + 20;
    function follow(force) { var b = origin(); moveDrag(d, a.x + b.x, a.y + b.y, force); }
    await glide(a, tx, ty, null, follow);
    await sleep(140);
    follow(true);
    a.el.classList.remove('down');
    await new Promise(function (res) { endDrag(d, res); });
    if (a.m.agent && to === 'in_progress') setAssignee(el, a.id);
  }
  async function actComment(a, el) {
    if (!(await reach(a, el, .8, .32))) return;
    await click(a);
    note(a.id, 'commented', el._d.k);
    say(a, SAY[sayAt++ % SAY.length]);   // in turn, so two members never say the same thing at once
    await sleep(900);
  }
  // The next question of the pool, about the issue on el.
  function ask(from, el) {
    var q = ASKS[askAt++ % ASKS.length];
    addReq({ id: 'q' + (++reqN), from: from, k: el._d.k, kind: 'choice', mins: 0, at: Date.now(),
      title: q.title, html: '<p>' + esc(q.text) + '</p>', yes: 'went on with ZIR-' + el._d.k,
      options: q.options.map(function (o, i) { return { id: 'o' + i, label: o[0], detail: o[1] }; }) }, true);
  }
  async function actAsk(a, el) {
    if (!(await reach(a, el, .3, .78))) return;
    await click(a);
    if (!el._d.w && openReqs().length < 3) {
      ask(a.id, el);
      say(a, 'Asked you in the Inbox.');
    }
    await sleep(900);
  }
  async function actCreate(a) {
    if (!addBtn || !shows(addBtn)) return;
    var p = pt(addBtn, .5, .5);
    await glide(a, p.x, p.y);
    addBtn.classList.add('zk-hit'); setTimeout(function () { if (addBtn) addBtn.classList.remove('zk-hit'); }, 320);
    await click(a);
    var src = POOL[poolAt++ % POOL.length];
    var el = makeItem(newIssue({ k: nextKey++, t: src[0], s: 'todo', e: src[1], l: src[2] }));
    flip(function () { lists.todo.insertBefore(el, lists.todo.firstChild); });
    el.classList.add('zk-new');
    note(a.id, 'created', el._d.k);
    refresh(false);
    await sleep(500);
  }

  function idle(s) { return items(s).filter(function (e) { return !e._drag && !e._res && shows(e); }); }
  function choose(a) {
    var cap = phone ? 4 : 3;
    var todo = idle('todo'), prog = idle('in_progress'), rev = idle('in_review');
    var room = function (s) { return lists[s].children.length < cap && landing(s); };
    var o = [];
    if (a.m.agent) {
      var mine2 = prog.filter(function (e) { return e._d.a === a.id; });
      var mp = mine2.filter(function (e) { return !e._d.w; });   // it does not touch an issue while it waits for you
      if (mp.length && room('in_review')) o.push([3, function () { return actMove(a, pick(mp), 'in_review'); }]);
      if (mp.length) o.push([1.6, function () { return actComment(a, pick(mp)); }]);
      if (mp.length && openReqs().length < 3) o.push([1.3, function () { return actAsk(a, pick(mp)); }]);
      var take = todo.filter(function (e) { return !e._d.a || e._d.a === a.id; });
      if (take.length && mine2.length < 2 && room('in_progress')) o.push([mp.length ? 1.4 : 4, function () { return actMove(a, take[0], 'in_progress'); }]);
      if (items('todo').length < 2) o.push([2.4, function () { return actCreate(a); }]);
      if (!o.length && rev.length) o.push([1, function () { return actComment(a, pick(rev)); }]);
    } else {
      // The issue of a draft the phone approved by itself stays open: the visitor gets that request again in the Inbox.
      var ok = rev.filter(function (e) {
        return !e._d.w && !reqs.some(function (r) { return r.kind === 'draft' && r.k === e._d.k && r.ans && r.ans.auto; });
      });
      if (ok.length && landing('done')) o.push([3.2, function () { return actMove(a, pick(ok), 'done'); }]);
      var own = todo.filter(function (e) { return e._d.a === a.id; });
      if (own.length && room('in_progress')) o.push([1.4, function () { return actMove(a, own[0], 'in_progress'); }]);
      var ownP = prog.filter(function (e) { return e._d.a === a.id; });
      if (ownP.length && room('in_review')) o.push([1.6, function () { return actMove(a, ownP[0], 'in_review'); }]);
      if (items('todo').length < 3) o.push([1.6, function () { return actCreate(a); }]);
      var talk = prog.filter(function (e) { return !e._d.w; });
      if (talk.length) o.push([.8, function () { return actComment(a, pick(talk)); }]);
    }
    if (!o.length) return null;
    var sum = o.reduce(function (s, x) { return s + x[0]; }, 0), r = Math.random() * sum;
    for (var i = 0; i < o.length; i++) { r -= o[i][0]; if (r <= 0) return o[i][1]; }
    return o[o.length - 1][1];
  }

  // ---------------------------------------------------------------- the Inbox: what the agents asked the visitor
  function byId(id) { for (var i = 0; i < reqs.length; i++) if (reqs[i].id === id) return reqs[i]; return null; }
  function openReqs() { return reqs.filter(function (r) { return !r.ans; }); }
  function unread() { return MENTIONS.filter(function (m) { return !m.read; }).length; }
  function setWait(k) {
    var d = issues[k]; if (!d || !d.el) return;
    var on = openReqs().some(function (r) { return r.k === k; }), el = d.el, chip = el.querySelector('.waiting-mark');
    d.w = on;
    if (on && !chip) {
      if (phone) el.querySelector('.r-title').insertAdjacentHTML('beforeend', WAITM); else el.querySelector('.k-meta').insertAdjacentHTML('afterbegin', WAITM);
      el.querySelector('.waiting-mark').classList.add('zk-in');
    }
    if (!on && chip) chip.remove();
  }
  function syncCount() {
    var n = openReqs().length;
    if (n === countShown) return;
    countShown = n;
    var end = root.querySelector('.side .nav-item.has-count .end');
    end.hidden = n === 0; end.firstChild.textContent = n;
    var tc = root.querySelector('.tabbar .count'); tc.hidden = n === 0; tc.textContent = n;
    kick(end.firstChild, 'bump');
  }
  function addReq(def, fresh) {
    var r = {};
    for (var key in def) r[key] = def[key];
    r.at = r.at || Date.now() - r.mins * 60000;
    r.ans = null; r.read = false; r.fresh = !!fresh; r.words = ''; r.wordsOpen = false; r.diff = false; r.pick = null;
    if (r.kind === 'draft') r.val = r.draft;
    r.seed = !fresh;   // there from the start, not asked since
    if (fresh) {
      reqs.unshift(r);
      var d = issues[r.k];
      tell({ zk: 'ask', def: JSON.parse(JSON.stringify(def)), issue: d && { k: d.k, t: d.t, s: d.s, a: d.a, e: d.e, l: d.l } });
    } else reqs.push(r);
    log.push({ who: r.from, kind: 'asked', k: r.k, at: r.at });
    setWait(r.k); syncCount(); pulseSoon();
    if (view === 'inbox') renderInbox();
    return r;
  }
  function age(r) { return shortAge((Date.now() - r.at) / 60000); }
  function ago(at) { var a = shortAge((Date.now() - at) / 60000); return a === 'now' ? 'just now' : a + ' ago'; }
  function changesOf(r) { return r.kind === 'draft' && r.val !== r.draft ? countChanges(diffWords(r.draft, r.val)) : 0; }
  function issueOf(r) { return issues[r.k] || { t: '', s: 'in_progress' }; }

  function reqRowHTML(r) {
    var k = KIND[r.kind];
    return '<a class="ib-item rq-row-a rq-row-d' + (r.id === selId && (!phone || hasSel) ? ' on' : '') + (r.ans ? ' done' : '') + (r.fresh ? ' zk-new' : '') + '" data-r="' + r.id + '" role="button" tabindex="0">' + av(r.from, 's28') +
      '<div style="min-width:0"><div class="ib-l1"><span class="rq-byline"><b>' + MEM[r.from].name + '</b></span><span class="time">' + age(r) + '</span></div>' +
      '<div class="ib-l2">' + esc(r.title) + '</div>' +
      (r.ans ? '<div class="ib-l3 rq-said">' + ic('check', 'i sm') + '<span>' + esc(r.ans.short) + '</span></div>'
        : '<div class="ib-l3 rq-row-meta">' + ic(k.icon, 'i sm') + '<span class="rq-row-kind">' + k.label + '</span><span class="key">ZIR-' + r.k + '</span></div>') + '</div></a>';
  }
  function mentionRowHTML(m) {
    var d = issues[m.k] || { t: '' };
    return '<a class="ib-item nb-row' + (m.read ? ' read' : '') + '" data-m="' + m.id + '" role="button" tabindex="0">' + (m.read ? '' : '<i class="nb-dot"></i>') + av(m.from, 's28') +
      '<div class="nb-body"><div class="nb-l1"><b>' + MEM[m.from].name + '</b><span class="nb-what">mentioned you</span><span class="nb-time">' + m.time + '</span></div>' +
      '<div class="nb-l2"><span class="nb-key">ZIR-' + m.k + '</span>' + esc(d.t) + '</div><div class="nb-l3">' + esc(m.text) + '</div></div></a>';
  }
  function segHTML() {
    var n = openReqs().length, u = unread();
    return '<div class="ib-seg"><div class="seg" role="group" aria-label="Inbox"><button type="button" class="' + (tab === 'decisions' ? 'on' : '') + '" data-seg="decisions" aria-pressed="' + (tab === 'decisions') + '">Decisions' + (n ? '<span class="num">' + n + '</span>' : '') + '</button>' +
      '<button type="button" class="' + (tab === 'mentions' ? 'on' : '') + '" data-seg="mentions" aria-pressed="' + (tab === 'mentions') + '">Mentions' + (u ? '<span class="num">' + u + '</span>' : '') + '</button></div></div>';
  }
  function emptyHTML(h, p) { return '<div class="empty"><div>' + ic('inbox') + '<h2>' + h + '</h2><p>' + p + '</p></div></div>'; }

  function variantMedia(id) {
    return '<span class="zk-vm"><img class="zk-vm-bot" src="' + AVATARS['pick-' + id] + '" alt="" draggable="false"></span>';
  }
  function approveLabel(r) {
    var n = changesOf(r);
    return r.kind !== 'draft' ? 'Approve' : n ? 'Approve with ' + plural(n, 'change') : 'Approve as written';
  }
  function docHeadRight(r) {
    var n = changesOf(r);
    return n ? '<span class="rq-doc-count num">' + plural(n, 'change') + '</span><button class="rq-link" data-a="diff" aria-pressed="' + r.diff + '">' + (r.diff ? 'Edit' : 'Show changes') + '</button><button class="rq-link" data-a="reset">Reset</button>'
      : '<span class="rq-doc-hint">' + ic('pencil', 'i sm') + 'Click to edit</span>';
  }
  function docHTML(r, fixed) {
    var n = changesOf(r);
    return '<div class="rq-doc email' + (n ? ' changed' : '') + '"><div class="rq-doc-head">' + ic('mail', 'i sm') + '<span class="rq-doc-label">Create draft</span><span class="sp"></span>' +
      (fixed ? (n ? '<span class="rq-doc-count num">' + plural(n, 'change') + '</span>' : '') : docHeadRight(r)) + '</div>' +
      '<div class="rq-doc-meta">' + r.meta.map(function (m) { return '<div><span>' + m[0] + '</span><span>' + esc(m[1]) + '</span></div>'; }).join('') + '</div>' +
      (fixed || r.diff ? '<div class="rq-diff">' + diffHTML(diffWords(r.draft, r.val)) + '</div>'
        : '<textarea class="rq-doc-text" spellcheck="false" aria-label="Create draft">' + esc(r.val) + '</textarea>') + '</div>';
  }
  function blockHTML(r) {
    if (r.kind === 'draft') return '<section class="rq-block draft">' + docHTML(r) + '</section>';
    if (r.kind === 'variants') {
      return '<section class="rq-block variants"><div class="rq-variants grid" role="radiogroup" aria-label="' + esc(r.title) + '">' + r.options.map(function (o, i) {
        return '<div class="rq-variant' + (r.pick === o.id ? ' on' : '') + '"><button class="rq-variant-pick" role="radio" aria-checked="' + (r.pick === o.id) + '" data-o="' + o.id + '">' +
          '<span class="rq-variant-media">' + variantMedia(o.id) + '</span><span class="rq-variant-text"><span class="rq-opt-label"><kbd class="rq-key">' + (i + 1) + '</kbd>' + esc(o.label) +
          (o.rec ? '<span class="rq-rec">Recommended</span>' : '') + '</span></span></button></div>';
      }).join('') + '</div></section>';
    }
    if (r.kind === 'choice') {
      return '<section class="rq-block choice"><div class="rq-opts" role="radiogroup" aria-label="' + esc(r.title) + '">' + r.options.map(function (o, i) {
        return '<button role="radio" aria-checked="false" class="rq-opt" data-o="' + o.id + '"><kbd class="rq-key">' + (i + 1) + '</kbd><span class="rq-opt-body"><span class="rq-opt-label">' + esc(o.label) + '</span>' +
          (o.detail ? '<span class="rq-opt-detail">' + esc(o.detail) + '</span>' : '') + '</span>' + ic('enter', 'i sm rq-opt-go') + '</button>';
      }).join('') + '</div></section>';
    }
    return '';
  }
  function decides(r) { return r.kind === 'draft' || r.kind === 'approval'; }
  function wordsHTML(r) {
    var who = MEM[r.from].name, d = decides(r);
    if (!r.wordsOpen) return '<button class="rq-words-open" data-a="words">' + ic('message', 'i sm') + (d ? 'Add a note' : 'Answer in your own words instead') + '<kbd>W</kbd></button>';
    return '<div class="rq-words' + (r.words.trim() ? ' filled' : '') + '"><textarea class="rq-field" rows="2" placeholder="' + (d ? 'A note for ' + who + '\u2026' : 'Tell ' + who + ' in your own words\u2026') + '" aria-label="' + (d ? 'Note' : 'Your own words') + '">' + esc(r.words) + '</textarea>' +
      '<div class="rq-words-hint">' + (d ? 'Goes with your decision.' : r.words.trim() ? 'Your words replace the choices above.' : 'Instead of the choices above, if none fits.') + '</div></div>';
  }
  function hint(keys, word) { return '<span>' + keys + word + '</span>'; }
  var K = function (k) { return '<kbd>' + k + '</kbd>'; };
  function actionsHTML(r) {
    var send = '<span class="rq-kbds">' + K('\u2318') + K('\u21b5') + '</span>';
    if (decides(r)) {
      return '<div class="rq-d-actions decide"><div class="rq-d-actions-row"><span class="sp"></span><div class="rq-decide"><button class="btn" data-a="no" title="Reject">' + ic('x', 'i sm') + 'Reject</button>' +
        '<button class="btn primary" data-a="yes" title="Approve \u00b7 \u2318\u21b5">' + ic('check', 'i sm') + '<span data-approve>' + approveLabel(r) + '</span></button></div></div>' +
        '<div class="rq-hints rq-d-hints">' + hint(K('\u2318') + K('\u21b5'), 'approve') + hint(K('W'), 'own words') + '</div></div>';
    }
    var nOpt = r.options.length, pickHint = hint(K('1') + '\u2013' + K(String(nOpt)), r.kind === 'choice' ? 'answer' : 'pick');
    if (r.kind === 'choice' && !r.wordsOpen) return '<div class="rq-hints rq-d-hints">' + pickHint + hint(K('W'), 'own words') + '</div>';
    var o = r.pick && r.options.filter(function (x) { return x.id === r.pick; })[0], w = r.wordsOpen && r.words.trim();
    var sum = w ? 'Your own words' : o ? o.label : 'Pick one';
    return '<div class="rq-d-actions"><div class="rq-d-actions-row"><span class="rq-sum' + (w || o ? '' : ' muted') + '"><span class="rq-sum-text">' + esc(sum) + '</span></span>' +
      '<button class="btn primary" data-a="send"' + (w || o ? '' : ' disabled') + '>Send' + send + '</button></div>' +
      '<div class="rq-hints rq-d-hints">' + pickHint + hint(K('\u2318') + K('\u21b5'), 'send') + hint(K('W'), 'own words') + '</div></div>';
  }
  function answeredHTML(r) {
    var who = MEM[r.from].name, a = r.ans;
    return '<div class="rq-answered"><div class="rq-answered-head">' + av('you', 's16') + '<span>You answered <span class="time">' + ago(a.at) + '</span></span><span class="sp"></span>' +
      '<button class="rq-link" data-a="undo" title="Take the answer back: the request is open again">' + ic('reopen', 'i sm') + 'Reopen</button></div>' +
      '<div class="rq-ans-block"><div class="rq-ans-line">' + ic('check', 'i sm') + '<span class="rq-ans-k">' + KIND[r.kind].label + '</span><b>' + esc(a.short) + '</b></div>' +
      (r.kind === 'draft' && a.ok ? docHTML(r, true) : '') + (a.note ? '<div class="rq-ans-line">' + ic('message', 'i sm') + '<span class="rq-ans-k">Your words</span><b>' + esc(a.note) + '</b></div>' : '') + '</div>' +
      '<div class="rq-history"><div class="rq-history-k">In ZIR-' + r.k + '\u2019s activity</div>' +
      '<div class="rq-history-line">' + av('you', 's16') + '<span><b>You</b> answered <b>' + who + '</b>: <span class="q">' + esc(r.title) + '</span> <span class="arrow">\u2192</span> <span class="a">' + esc(a.short) + '</span></span><span class="time">' + ago(a.at) + '</span></div>' +
      (r.read ? '<div class="rq-history-line' + (r.readNow ? ' zk-new' : '') + '" style="margin-top:8px">' + av(r.from, 's16') + '<span><b>' + who + '</b> read your answer and ' + esc(a.then) + '</span><span class="time">' + ago(r.readAt) + '</span></div>'
        : '<div class="rq-history-line" style="margin-top:8px;color:var(--t4)">' + av(r.from, 's16') + '<span>' + who + ' reads it on its next sync</span></div>') +
      '</div></div>';
  }
  function detailHTML(r) {
    var k = KIND[r.kind], d = issueOf(r);
    var head = '<div class="rq-head rq-d-head">' + av(r.from, 's28') + '<span class="rq-byline"><b>' + MEM[r.from].name + '</b></span><span class="rq-d-kind">' + ic(k.icon, 'i sm') + k.label + '</span><span class="time">' + ago(r.at) + '</span></div>' +
      '<div class="rq-d-issue"><div class="rq-d-issue-line">' + st(d.s) + '<a class="key rq-d-issue-key" data-a="issue" role="button" tabindex="0" title="Open ZIR-' + r.k + '">ZIR-' + r.k + '</a>' +
      '<button class="rq-d-issue-toggle" data-a="issue"><span class="rq-d-issue-title">' + esc(d.t) + '</span>' + ic('arrowOut', 'i sm rq-d-issue-chev') + '</button></div></div>' +
      '<h1 class="rq-title">' + esc(r.title) + '</h1><div class="rq-a-view"><div class="rq-text">' + r.html + '</div></div>';
    if (r.ans) return '<div class="rq-a-inner rq-d-inner">' + head + answeredHTML(r) + '</div>';
    var block = blockHTML(r);
    return '<div class="rq-a-inner rq-d-inner">' + head + (block ? '<div class="rq-controls">' + block + '</div>' : '') + wordsHTML(r) + actionsHTML(r) + '</div>';
  }
  function receiptHTML() {
    var r = receipt; if (!r || !r.ans) return '';
    return '<div class="rq-receipt" role="status"><div class="rq-receipt-in"><span class="rq-receipt-ck">' + ic('check', 'i sm') + '</span><span class="rq-receipt-a">' + esc(r.ans.short) + '</span>' +
      '<span class="rq-receipt-q">' + esc(r.title) + ' \u00b7 ' + MEM[r.from].name + ' reads it on its next sync</span><button class="rq-receipt-undo" data-a="undo-receipt">Undo</button></div></div>';
  }
  function grow(ta) { if (ta) { ta.style.height = 'auto'; ta.style.height = ta.scrollHeight + 2 + 'px'; } }

  function renderInboxTop() {
    var r = tab === 'decisions' ? byId(selId) : null, sel = hasSel && r;
    var m = sel ? ' hide-m' : '';
    ibTop.innerHTML = (sel ? '<a class="back" data-a="back" role="button" tabindex="0" aria-label="Back">' + ic('back') + '</a>' : '') +
      '<nav class="crumb" aria-label="Breadcrumb"><a class="zk-inert' + m + '">Inbox</a><span class="sep' + m + '">/</span><span class="scope-crumb' + m + '"><button type="button" class="scope zk-inert" tabindex="-1">' + TILES +
      '<span class="scope-words">All projects</span>' + ic('chevDown', 'i sm') + '</button></span>' + (r ? '<span class="sep hide-m">/</span><b' + (sel ? '' : ' class="hide-m"') + '>' + MEM[r.from].name + '</b>' : '') + '</nav>' +
      '<div class="right"><button class="icon-btn show-m zk-inert" aria-label="Search" tabindex="-1">' + ic('search') + '</button></div>';
  }
  function renderInboxList() {
    var html = segHTML();
    if (tab === 'mentions') html += MENTIONS.map(mentionRowHTML).join('');
    else {
      var open = openReqs(), done = reqs.filter(function (r) { return r.ans; });
      html += open.map(reqRowHTML).join('');
      if (done.length) html += '<button class="ib-sec" data-a="answered" aria-expanded="' + ansOpen + '">' + ic('chevRight', 'i sm chev' + (ansOpen ? ' open' : '')) + 'Answered<span class="num" style="font-weight:400">' + done.length + '</span></button>' + (ansOpen ? done.map(reqRowHTML).join('') : '');
    }
    ibList.innerHTML = html;
    reqs.forEach(function (r) { r.fresh = false; });
  }
  var detailOf = null;   // the id of the request the detail pane shows
  function renderDetail(keepScroll) {
    var field = document.activeElement;
    // Someone is writing here: a member's move must not replace the field under their cursor. Only the receipt may leave.
    if (tab === 'decisions' && detailOf !== null && detailOf === selId && field && field.matches('textarea, input') && ibDetail.contains(field)) {
      var gone = !receipt && ibDetail.querySelector('.rq-receipt');
      if (gone) { gone.remove(); ibDetail.classList.remove('has-receipt'); }
      return;
    }
    detailOf = null;
    var top = ibDetail.scrollTop, rc = receiptHTML();
    if (tab === 'mentions') {
      ibDetail.className = 'ib-detail';
      var u = unread();
      ibDetail.innerHTML = emptyHTML(u ? u + ' unread' : 'All read', 'Pick a mention to open its issue.');
      return;
    }
    var r = byId(selId);
    ibDetail.className = 'ib-detail' + (r ? ' rq-a rq-d' : '') + (rc ? ' has-receipt' : '');
    ibDetail.innerHTML = rc + (r ? detailHTML(r) : emptyHTML('Nothing waits for you', 'When an agent needs a decision, it lands here.'));
    if (r) { r.readNow = false; detailOf = r.id; }
    grow(ibDetail.querySelector('.rq-doc-text'));
    ibDetail.scrollTop = keepScroll ? top : 0;
  }
  function renderInbox(keepScroll) {
    inboxEl.className = 'inbox ' + (tab === 'mentions' ? 'nb-inbox' : 'rq-inbox') + (hasSel && tab === 'decisions' && byId(selId) ? ' has-sel' : '');
    renderInboxTop(); renderInboxList(); renderDetail(keepScroll);
  }
  function select(id, explicit) {
    selId = id; if (explicit) hasSel = true;
    var r = byId(id);
    if (r && r.ans) ansOpen = true;
    renderInbox();
  }
  function firstOpen() { return (openReqs()[0] || {}).id || null; }

  function answer(r, a) {
    a.at = Date.now();
    if (playing && !taken) a.auto = true;   // answered by the phone's script, not by the visitor
    tell({ zk: 'answer', id: r.id, a: JSON.parse(JSON.stringify(a)), val: r.val });
    r.ans = a; r.read = false; nAnswers++;
    note('you', 'answered', r.k);
    setWait(r.k); syncCount();
    receipt = r; clearTimeout(receiptTimer);
    receiptTimer = setTimeout(function () { receipt = null; if (view === 'inbox') renderDetail(true); }, 6000);
    // like the real Inbox: the next open request comes up, the answer stays as a receipt with Undo
    var next = firstOpen();
    selId = next; if (!next) hasSel = false;
    renderInbox();
    clearTimeout(r.timer);
    r.timer = setTimeout(function () {   // the agent syncs, reads the answer and goes on
      r.read = true; r.readNow = true; r.readAt = Date.now();
      note(r.from, 'commented', r.k);
      var actor = actors.filter(function (x) { return x.id === r.from; })[0];
      if (actor && view === 'board') { if (held) pickUp(actor, r); else say(actor, 'Got your answer.'); }
      if (view === 'inbox' && selId === r.id) renderDetail(true);
    }, 3200);
  }
  // While the phone plays, the board holds still (hold()). Then the agent comes for its answer: it goes to its issue and
  // moves it on.
  var held = false, coming = null;
  function pickUp(a, r) {
    var d = issues[r.k], el = d && d.el;
    if (a.busy || !free(el) || !shows(el)) { say(a, 'Got your answer.'); return; }
    a.busy = true; running++;
    coming = (async function () {
      if (await reach(a, el, .55, .5)) {
        say(a, 'Got your answer.'); await sleep(1000);
        if (d.s === 'in_progress' && !d.w && landing('in_review')) await actMove(a, el, 'in_review');
      }
    })().catch(function () {}).then(function () { a.busy = false; running--; coming = null; });
  }
  // What the phone's script answered is open again when the visitor comes to the Inbox: there is something to answer,
  // with its first text and nothing picked.
  function restock() {
    reqs.slice().reverse().forEach(function (r) {
      if (!(r.seed && r.ans && r.ans.auto && issues[r.k] && issues[r.k].s !== 'done')) return;
      if (r.draft) r.val = r.draft;
      r.pick = null;
      undo(r);
    });
  }
  function undo(r) {
    tell({ zk: 'undo', id: r.id, val: r.val, pick: r.pick });
    clearTimeout(r.timer); r.ans = null; r.read = false; nAnswers--;
    log = log.filter(function (e) { return !(e.kind === 'answered' && e.k === r.k); });
    if (receipt === r) { receipt = null; clearTimeout(receiptTimer); }
    setWait(r.k); syncCount();
    selId = r.id;
    renderInbox(); pulseSoon();
  }
  function noteOf(r) { return r.words.trim(); }
  function send(r) {
    if (r.wordsOpen && noteOf(r)) return answer(r, { short: noteOf(r), words: true, then: r.yes });
    var o = r.pick && r.options.filter(function (x) { return x.id === r.pick; })[0];
    if (o) answer(r, { short: o.label, pick: o.id, then: r.yes });
  }
  function decide(r, yes) {
    var n = changesOf(r);
    answer(r, { ok: yes, short: yes ? (r.kind === 'draft' ? (n ? 'Approved with ' + plural(n, 'change') : 'Approved as written') : 'Approved') : 'Rejected', note: noteOf(r), then: yes ? r.yes : r.no });
  }
  function pickOption(r, id) {
    var o = r.options.filter(function (x) { return x.id === id; })[0]; if (!o) return;
    if (r.kind === 'choice') return answer(r, { short: o.label, pick: o.id, then: r.yes });
    r.pick = r.pick === id ? null : id;
    renderDetail(true);
  }

  // ---------------------------------------------------------------- Pulse: what everyone did, as sentences
  function note(who, kind, k) { log.push({ who: who, kind: kind, k: k, at: Date.now() }); pulseSoon(); }
  var pulseTimer = 0;
  function pulseSoon() { if (view !== 'pulse' || pulseTimer) return; pulseTimer = setTimeout(function () { pulseTimer = 0; renderPulse(); }, 250); }
  var PL = function (text, k) { return '<span' + (text.length < 22 ? ' class="pu-nb"' : '') + '><a class="pu-link"' + (k ? ' data-a="issue" data-k="' + k + '" role="button" tabindex="0"' : '') + '>' + esc(text) + '</a></span>'; };
  var PB = function (text, act) { return '<span class="pu-nb"><button type="button" class="pu-link' + (act ? '' : ' zk-inert') + '"' + (act ? ' data-a="' + act + '"' : ' tabindex="-1"') + '>' + esc(text) + '</button></span>'; };
  function sel(label, tiles, words) {
    return '<span class="pu-nb"><button type="button" class="pu-sel zk-inert" aria-label="' + label + '" tabindex="-1"><span class="pu-face"><span class="pu-tiles">' + tiles + '</span><span class="pu-words">' + words + '</span></span>' + ic('chevDown') + '</button>';
  }
  function tile(inner) { return '<span class="pu-tile">' + inner + '</span>'; }
  function pulseData() {
    var per = {};
    Object.keys(MEM).forEach(function (id) { per[id] = { id: id, fin: [], touched: [], created: [], answered: 0, last: 0 }; });
    log.forEach(function (e) {
      var p = per[e.who]; if (!p) return;
      p.last = Math.max(p.last, e.at);
      if (e.kind === 'finished') { if (p.fin.indexOf(e.k) < 0) p.fin.push(e.k); }
      else if (e.kind === 'created') p.created.push(e.k);
      else if (e.kind === 'answered') p.answered++;
      else if (p.touched.indexOf(e.k) < 0) p.touched.push(e.k);
    });
    return per;
  }
  function joinWords(parts) {
    if (parts.length < 2) return parts.join('');
    return parts.slice(0, -1).join('<span>, </span>') + ' <span>and</span> ' + parts[parts.length - 1];
  }
  function resultHTML(p) {
    var parts = [], t = function (k) { return issues[k] ? issues[k].t : 'ZIR-' + k; };
    if (p.answered) parts.push('<span>answered</span> ' + PB(plural(p.answered, 'question'), 'inbox'));
    if (p.fin.length === 1) parts.push('<span>finished</span> ' + PL(t(p.fin[0]), p.fin[0]));
    else if (p.fin.length > 1) parts.push('<span>finished</span> ' + PB(plural(p.fin.length, 'issue')));
    else if (!p.answered || p.touched.length) {
      var tt = p.touched.filter(function (k) { return p.created.indexOf(k) < 0; });
      if (tt.length === 1) parts.push('<span>updated</span> ' + PL(t(tt[0]), tt[0]));
      else if (tt.length > 1) parts.push('<span>worked on</span> ' + PB(plural(tt.length, 'issue')));
    }
    if (p.created.length === 1) parts.push('<span>created</span> ' + PL(t(p.created[0]), p.created[0]));
    else if (p.created.length > 1) parts.push('<span>created</span> ' + PB(plural(p.created.length, 'issue')));
    return parts.length ? joinWords(parts) : '';
  }
  function factsHTML(id) {
    var prog = 0, rev = 0, k;
    for (k in issues) { var d = issues[k]; if (d.a === id && d.el && !d.el._gone) { if (d.s === 'in_progress') prog++; else if (d.s === 'in_review') rev++; } }
    var asks = openReqs().filter(function (r) { return r.from === id; }).length, li = '';
    if (prog || rev) {
      li += '<li>' + ic('factProg') + '<div>' + (prog ? PB(plural(prog, 'issue')) + ' <span>in progress</span>' + (rev ? ' <span>and</span> ' + PB(String(rev)) + ' <span>in review</span>' : '')
        : PB(plural(rev, 'issue')) + ' <span>in review</span>') + '</div></li>';
    }
    if (asks) li += '<li class="hot">' + ic('factDecide') + '<div>' + PB(plural(asks, 'decision'), 'inbox') + ' <span>waiting for you</span></div></li>';
    return li ? '<ul class="pu-facts">' + li + '</ul>' : '';
  }
  var pulseSig = {};
  function renderPulse() {
    var per = pulseData(), fin = {}, n = openReqs().length;
    log.forEach(function (e) { if (e.kind === 'finished') fin[e.k] = 1; });
    var nf = Object.keys(fin).length;
    var html = '<h1 class="pu-headline"><span>In the </span>' + sel('Period: last 24 hours', tile(ic('clock', 'pu-clock')), 'last 24 hours') + ',</span> ' +
      sel('Members: humans and agents', tile(av('you')) + tile(av('tenex')) + (phone ? '' : tile(av('scout'))), 'humans and agents') + '</span> <span>finished </span>' +
      PB(nf ? plural(nf, 'issue') : 'no issues') + ' <span>in </span>' + sel('Projects: Zirkular', tile('<span class="pu-proj">' + ic('box') + '</span>'), 'Zirkular') + '.</span> ' +
      (n ? PB(plural(n, 'decision'), 'inbox') + ' <span>' + (n === 1 ? 'is' : 'are') + ' waiting for you.</span>' : '') + '</h1>';
    var sig = {};
    ['you', 'tenex', 'scout', 'juno', 'maya'].forEach(function (id) {
      var p = per[id], res = resultHTML(p), facts = MEM[id].agent ? factsHTML(id) : '';
      if (!res && !facts) return;
      sig[id] = res + facts;
      html += '<section class="pu-person' + (pulseSig[id] !== undefined && pulseSig[id] !== sig[id] ? ' zk-in' : '') + '" aria-label="' + MEM[id].name + '">' + av(id, 's28') +
        '<div class="pu-said"><div class="pu-result"><button type="button" class="pu-name zk-inert" tabindex="-1">' + MEM[id].name + '</button> ' +
        (res || '<span>is at work</span>') + '<span class="pu-gap"> </span>' + (p.last ? '<time>' + hhmm(p.last) + '</time>' : '') + '</div>' + facts + '</div></section>';
    });
    pulseSig = sig;
    pulseEl.innerHTML = html;
  }

  // ---------------------------------------------------------------- pages
  function setView(v, id) {
    if (v === 'inbox' && !PANE && !id) restock();
    view = v === 'inbox' || v === 'pulse' ? v : 'board';
    for (var k in mains) { mains[k].classList.toggle('zk-off', k !== view); mains[k].classList.toggle('zk-on', k === view); }
    [].forEach.call(root.querySelectorAll('[data-v]'), function (b) { b.classList.toggle('on', b.getAttribute('data-v') === view); });
    curs.classList.toggle('off', view !== 'board');
    layer.classList.toggle('off', view !== 'board');   // a card a member drags must not show over the Inbox or Pulse
    try { if (window.parent !== window) window.parent.postMessage({ zk: 'view', view: view }, '*'); } catch (_) {}
    if (view === 'inbox') {
      tab = 'decisions'; hasSel = false;
      if (id && byId(id)) { selId = id; hasSel = true; }
      if (!byId(selId) || byId(selId).ans && !id) selId = firstOpen();
      renderInbox();
    } else if (view === 'pulse') { pulseSig = {}; renderPulse(); mains.pulse.querySelector('.content').scrollTop = 0; }
  }
  function openIssue(k) {
    setView('board');
    var d = issues[k]; if (!d || !d.el || d.el._gone) return;
    if (phone && d.el.scrollIntoView) d.el.scrollIntoView({ block: 'center' });
    kick(d.el, 'zk-flash');
  }

  root.addEventListener('click', function (e) {
    var t = e.target, el;
    if (!t.closest) return;
    if (PANE && t.closest('.tabbar, [data-a="issue"], [data-m]')) return;   // the phone shows the Inbox only
    if ((el = t.closest('[data-v]'))) { setView(el.getAttribute('data-v')); return; }
    if ((el = t.closest('.waiting-mark'))) {          // an issue's "Waiting" mark opens its request
      if (performance.now() - lastDrag < 350) return;
      var it = el.closest('.zk-it'), rq = it && openReqs().filter(function (r) { return r.k === it._d.k; })[0];
      if (rq) setView('inbox', rq.id);
      return;
    }
    if ((el = t.closest('[data-seg]'))) { tab = el.getAttribute('data-seg'); hasSel = false; renderInbox(); return; }
    if ((el = t.closest('[data-r]'))) { select(el.getAttribute('data-r'), true); return; }
    if ((el = t.closest('[data-m]'))) {
      var m = MENTIONS.filter(function (x) { return x.id === el.getAttribute('data-m'); })[0];
      if (m) { m.read = true; openIssue(m.k); }
      return;
    }
    el = t.closest('[data-a]'); if (!el) return;
    var act = el.getAttribute('data-a'), r = byId(selId);
    if (act === 'inbox') return setView('inbox');
    if (act === 'issue') return openIssue(el.getAttribute('data-k') || (r && r.k));
    if (act === 'back') { hasSel = false; renderInbox(); return; }
    if (act === 'answered') { ansOpen = !ansOpen; renderInboxList(); return; }
    if (act === 'undo-receipt') { if (receipt) undo(receipt); return; }
    if (!r) return;
    if (act === 'undo') undo(r);
    else if (act === 'words') { r.wordsOpen = true; renderDetail(true); var ta = ibDetail.querySelector('.rq-words textarea'); if (ta) ta.focus(); }
    else if (act === 'diff') { r.diff = !r.diff; renderDetail(true); }
    else if (act === 'reset') { r.val = r.draft; r.diff = false; renderDetail(true); }
    else if (act === 'send') send(r);
    else if (act === 'yes' || act === 'no') decide(r, act === 'yes');
  });
  ibDetail.addEventListener('click', function (e) {
    var el = e.target.closest && e.target.closest('[data-o]'), r = byId(selId);
    if (el && r && !r.ans) pickOption(r, el.getAttribute('data-o'));
  });
  ibDetail.addEventListener('input', function (e) {
    var r = byId(selId), t = e.target; if (!r) return;
    if (t.classList.contains('rq-doc-text')) {
      r.val = t.value; grow(t);
      var doc = t.closest('.rq-doc'), n = changesOf(r);
      doc.classList.toggle('changed', n > 0);
      var head = doc.querySelector('.rq-doc-head');
      while (head.lastChild && !(head.lastChild.classList && head.lastChild.classList.contains('sp'))) head.removeChild(head.lastChild);
      head.insertAdjacentHTML('beforeend', docHeadRight(r));
      var lab = ibDetail.querySelector('[data-approve]'); if (lab) lab.textContent = approveLabel(r);
    } else if (t.classList.contains('rq-field')) {
      r.words = t.value; grow(t);
      t.parentNode.classList.toggle('filled', !!noteOf(r));
      if (!decides(r)) {
        var hintEl = t.parentNode.querySelector('.rq-words-hint'); if (hintEl) hintEl.textContent = noteOf(r) ? 'Your words replace the choices above.' : 'Instead of the choices above, if none fits.';
        var old = ibDetail.querySelector('.rq-d-actions, .rq-a-inner > .rq-hints');
        if (old) old.outerHTML = actionsHTML(r);
      }
    }
  });
  document.addEventListener('keydown', function (e) {
    var t = e.target, typing = t && (t.tagName === 'TEXTAREA' || t.tagName === 'INPUT');
    if (!typing && (e.key === 'Enter' || e.key === ' ')) {
      var go = t.closest && t.closest('[role="button"]');
      if (go) { e.preventDefault(); go.click(); return; }
    }
    if (view !== 'inbox' || tab !== 'decisions') return;
    var r = byId(selId); if (!r || r.ans) return;
    if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') { e.preventDefault(); if (decides(r)) decide(r, true); else send(r); return; }
    if (typing || e.metaKey || e.ctrlKey || e.altKey) return;
    if (e.key === 'w' || e.key === 'W') { e.preventDefault(); r.wordsOpen = true; renderDetail(true); var ta = ibDetail.querySelector('.rq-words textarea'); if (ta) ta.focus(); return; }
    if (r.options && /^[1-9]$/.test(e.key)) { var o = r.options[+e.key - 1]; if (o) { e.preventDefault(); pickOption(r, o.id); } }
  });

  // ---------------------------------------------------------------- the phone plays by itself
  // One decision from start to end: open it, read it, answer it. A soft dot shows each touch. The visitor's first touch,
  // scroll or key stops it for good: the events the script makes itself are not trusted ones.
  var playing = false, taken = false, dot = null;
  if (PANE === 'inbox') {
    dot = document.createElement('i'); dot.className = 'zk-touch'; root.appendChild(dot);
    ['pointerdown', 'wheel', 'keydown'].forEach(function (type) {
      window.addEventListener(type, function (e) {
        if (!e.isTrusted || taken) return;
        taken = true; dot.classList.remove('on'); tell({ zk: 'taken' });
      }, { capture: true, passive: true });
    });
  }
  async function beat(ms) { await sleep(ms); if (taken) throw 0; }
  // Scrolls the request only, until el and some room under it are above the buttons. scrollIntoView would also move the
  // page round the frame. True when it had to move.
  function scrollInto(el, room) {
    var box = ibDetail.getBoundingClientRect(), r = el.getBoundingClientRect(), foot = ibDetail.querySelector('.rq-d-actions');
    var bottom = foot && !foot.contains(el) ? foot.getBoundingClientRect().top : box.bottom, over = r.bottom + room - bottom;
    if (over <= 0) return false;
    ibDetail.scrollBy({ top: Math.min(over, r.top - box.top - 12), behavior: 'smooth' });
    return true;
  }
  function dotAt(x, y) { dot.style.left = x + 'px'; dot.style.top = y + 'px'; dot.classList.add('on'); }
  async function tap(q) {
    var el = root.querySelector(q); if (!el) throw 0;
    if (ibDetail.contains(el) && scrollInto(el, 14)) await beat(650);
    var r = el.getBoundingClientRect();
    dotAt(r.left + r.width * .62, r.top + r.height * .56); await beat(260);
    dot.classList.add('down'); await beat(150);
    dot.classList.remove('on', 'down');
    (el.isConnected ? el : root.querySelector(q)).click();   // the page may have been drawn again meanwhile
  }
  function push() { kick(ibDetail, 'zk-push'); }   // the next screen comes in
  // One change to the agent's draft, typed, before it is approved. A draft the visitor changed stays as it is.
  async function edit(r) {
    var after = 'Thanks for asking', added = ', and sorry for the wait', i = r.val.indexOf(after);
    if (i < 0 || r.val !== r.draft) return;
    i += after.length;
    var ta = ibDetail.querySelector('.rq-doc-text');
    ibDetail.scrollBy({ top: ta.getBoundingClientRect().top - ibDetail.getBoundingClientRect().top - 110, behavior: 'smooth' });
    await beat(1000);
    var box = ta.getBoundingClientRect();
    dotAt(box.left + 158, box.top + 62); await beat(260);
    dot.classList.remove('on'); await beat(200);
    for (var n = 1; n <= added.length; n++) {
      ta = ibDetail.querySelector('.rq-doc-text'); if (!ta) throw 0;
      ta.value = r.draft.slice(0, i) + added.slice(0, n) + r.draft.slice(i);
      ta.dispatchEvent(new Event('input', { bubbles: true }));
      await beat(added[n - 1] === ' ' ? 90 : 48);
    }
  }
  // Answers the request that is up, or opens the first one. False when there is none or the visitor took over.
  async function play() {
    if (!dot || playing || taken || !openReqs().length) return false;
    playing = true;
    try {
      if (!hasSel || !byId(selId) || byId(selId).ans) { await beat(1100); await tap('.ib-item[data-r="' + firstOpen() + '"]'); push(); }
      var r = byId(selId);
      await beat(r.kind === 'draft' ? 1500 : 1900);
      if (r.kind === 'draft') { await edit(r); await beat(800); await tap('[data-a=yes]'); }
      else if (r.kind === 'approval') await tap('[data-a=yes]');
      else if (r.kind === 'choice') await tap('[data-o="' + r.options[0].id + '"]');
      else { await tap('[data-o="' + r.options[1].id + '"]'); await beat(900); await tap('[data-a=send]'); }
      if (hasSel) push();
      return true;
    } catch (_) { return false; } finally { playing = false; dot.classList.remove('on', 'down'); }
  }

  // ---------------------------------------------------------------- start
  renderBoard(true);
  // what happened before the visitor came, for Pulse
  [['maya', 'finished', 3, 310], ['tenex', 'finished', 2, 205], ['tenex', 'moved', 4, 96], ['tenex', 'moved', 16, 61], ['juno', 'moved', 12, 130], ['juno', 'moved', 5, 44], ['scout', 'moved', 14, 15], ['maya', 'created', 7, 170]]
    .forEach(function (x) { log.push({ who: x[0], kind: x[1], k: x[2], at: T0 - x[3] * 60000 }); });
  REQS.forEach(function (def) { addReq(def, false); });
  selId = reqs[0].id;
  setView(PANE ? 'inbox' : 'board');

  if (MQ.addEventListener) MQ.addEventListener('change', relayout); else if (MQ.addListener) MQ.addListener(relayout);
  function relayout() {
    if (mine) { var d = mine; mine = null; d.ph.parentNode.insertBefore(d.el, d.ph); d.ph.remove(); d.el._drag = null; d.el.classList.remove('zk-drag'); d.el.style.cssText = ''; }
    // an actor may hold a card in the drag layer: put it back first, the actor's move then ends on nothing
    [].slice.call(layer.children).forEach(function (el) { var g = el._drag; if (g) { g.ph.parentNode.insertBefore(el, g.ph); g.ph.remove(); el._drag = null; } });
    renderBoard(false);
    for (var k in issues) if (issues[k].w) { issues[k].w = false; setWait(+k); }
    if (view === 'inbox') renderInbox();
  }

  var running = 0;
  async function life(a, delay) {
    await sleep(delay);
    while (!dead) {
      if (held || !visible || document.hidden || REDUCED.matches || running >= 2) { await sleep(350); continue; }
      var act = choose(a);
      if (act) {
        running++; a.busy = true;
        try { await act(); nActions++; } catch (err) { if (window.console) console.warn('zk actor', err); }
        a.busy = false; running--;
        // drift to a calm place near the middle of the board
        var r = boardC.getBoundingClientRect(), o = origin();
        await glide(a, r.left - o.x + r.width * rnd(.12, .86), r.top - o.y + r.height * rnd(.3, .8), 900);
      }
      await sleep(rnd(2400, 6200));
    }
  }
  if (AUTOPLAY) {
    var cast = phone ? [['tenex', .62, .2], ['maya', .7, .62], ['juno', .3, .86]]
      : [['tenex', .34, .3], ['scout', .58, .62], ['juno', .16, .74], ['maya', .82, .36]];
    cast.forEach(function (c, i) { var a = new Actor(c[0], c[1], c[2]); actors.push(a); life(a, 900 + i * 1300); });
  }

  window.__mock = {
    state: function () {
      var o = { cols: {}, decisions: openReqs().length, folded: folded, actions: nActions, userMoves: nUser, phone: phone, visible: visible,
        view: view, tab: tab, selected: selId, hasSel: hasSel, answers: nAnswers, unread: unread(), log: log.length,
        requests: reqs.map(function (r) { return { id: r.id, k: r.k, kind: r.kind, from: r.from, open: !r.ans, read: r.read, changes: changesOf(r), pick: r.pick, answer: r.ans ? r.ans.short : null }; }),
        actors: actors.map(function (a) { return { id: a.id, x: Math.round(a.x), y: Math.round(a.y), busy: a.busy }; }) };
      ORDER.forEach(function (s) { o.cols[s] = items(s).map(function (e) { return e._d.k; }); });
      return o;
    },
    open: setView,

    // the phone: play one decision, or show the first one still (no motion)
    play: play,
    show: function () { var id = firstOpen(); if (id) setView('inbox', id); },
    // the window: resolves when the board is still, or when the agent has come for its answer
    hold: async function (on) {
      if (on) { held = true; for (var i = 0; i < 40 && running; i++) await sleep(100); }
      else { if (coming) await coming; held = false; }
    },
    // an agent asks about an issue it works on, also when that issue is out of view
    askNow: function () {
      if (openReqs().length > 2) return;
      var el = items('in_progress').filter(function (e) { return !e._d.w && !e._drag && e._d.a && MEM[e._d.a].agent; })[0];
      if (el) ask(el._d.a, el);
    },
    // what happened in the other frame
    ask: function (def, issue) {
      hush(function () {
        if (byId(def.id)) return;
        if (issue) { if (!issues[issue.k]) newIssue(issue); issues[issue.k].s = issue.s; }
        addReq(def, true);
      });
    },
    answer: function (id, a, val) {
      var r = byId(id); if (!r || r.ans) return;
      hush(function () {
        var was = selId, had = hasSel;
        if (val != null) r.val = val;
        answer(r, a);
        receipt = null;
        if (view !== 'inbox') return;
        if (was !== id && byId(was)) { selId = was; hasSel = had; }   // what is open here stays open
        renderInbox(true);
      });
    },
    undo: function (id, val, pick) {
      var r = byId(id); if (!r || !r.ans) return;
      hush(function () { if (val != null) r.val = val; r.pick = pick || null; undo(r); });
    },
    setVisible: function (v) { visible = !!v; },
    destroy: function () { dead = true; }
  };
  try { if (window.parent !== window) window.parent.postMessage({ zk: 'ready' }, '*'); } catch (_) {}
})();
