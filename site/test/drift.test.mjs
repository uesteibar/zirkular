// The mock app is drawn by the real app's stylesheet: every class it writes must still be in there.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { checkDrift } from '../lib/drift.mjs';

const WEB = new URL('../../web/', import.meta.url);
const drift = async (js, css) => (await checkDrift({ sources: { 'mock.js': js }, css, webDir: WEB })).missing;

test('a class the stylesheet does not define is reported, a defined one is not', async () => {
  const js = `var html = '<div class="card flat"><span class="title">x</span></div>';`;
  assert.deepEqual(await drift(js, '.card{color:red} .card .title:hover{color:blue}'), ['flat']);
});

test('classes joined from conditions are read, the values they are compared with are not', async () => {
  const js = `function row(r) { return '<a class="item' + (r.kind === 'draft' ? ' on' : '') + '" data-k="' + r.k + '">'; }`;
  assert.deepEqual(await drift(js, '.item{}'), ['on']);
});

test('classes handed to a helper are read at its call sites', async () => {
  const js = `
    function icon(n, cls) { return '<svg class="' + (cls == null ? 'i' : cls) + '">'; }
    function avatar(size) { var c = size ? ' ' + size : ''; return '<span class="av' + c + '">'; }
    icon('a'); icon('b', 'i sm'); avatar('s28'); avatar();
  `;
  assert.deepEqual(await drift(js, '.i{} .av{}'), ['s28', 'sm']);
});

test('classList, className and setAttribute count too', async () => {
  const js = `
    function kick(el, cls) { el.classList.remove(cls); el.classList.add(cls); }
    kick(node, 'flash');
    node.classList.toggle('open', node.kind === 'x');
    node.className = (phone ? 'row' : 'tile') + ' extra';
    node.setAttribute('class', 'plain');
  `;
  assert.deepEqual(await drift(js, ''), ['extra', 'flash', 'open', 'plain', 'row', 'tile']);
});

test('the mock\'s own zk- classes are exempt', async () => {
  const js = `el.classList.add('zk-drag'); var h = '<b class="zk-say row zk-x">';`;
  assert.deepEqual(await drift(js, '.row{}'), []);
});

test('a class in a declaration, a comment or an address does not count as defined', async () => {
  const js = `var h = '<b class="woff2 ghost quoted">';`;
  const css = '@font-face{src:url(/a.woff2)} /* .ghost */ .x::after{content:".quoted"}';
  assert.deepEqual(await drift(js, css), ['ghost', 'quoted', 'woff2']);
});

test('a class the check cannot follow is an error, not a pass', async () => {
  const js = `var h = '<b class="' + user.role + '">';`;
  await assert.rejects(drift(js, ''), /mock\.js:1.*cannot follow/s);
});
