// A touch screen zooms into a field under 16px when it gets focus. The stylesheets of the web app, in Chromium with
// touch emulation: every field that raises a keyboard is at least 16px, including fields the app has not made yet.
// node --test tools/scratch/touch-fields.test.ts   (needs Chromium; ZK_CHROMIUM names another one)
import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { after, before, test } from "node:test";
import type { Browser, Page } from "playwright-core";
import { chromium, playwright, TOUCH } from "./browser.ts";
import { ROOT } from "./server.ts";

const MIN_TOUCH_PX = 16;
const PHONE = { width: 390, height: 844 };
const WEB = join(ROOT, "web/src");

/** Every stylesheet of the web app, as the bundle has them: the same rules, the same cascade. */
function stylesheets(dir: string): string[] {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) return stylesheets(path);
    return entry.name.endsWith(".css") ? [readFileSync(path, "utf8")] : [];
  });
}

/** Fields with no class of their own are what the app's future fields look like; the last three have one. */
const FIELDS = [
  '<input type="text">',
  '<input type="search">',
  '<input type="email">',
  '<input type="url">',
  '<input type="tel">',
  '<input type="number">',
  '<input type="password">',
  '<input type="date">',
  '<input type="time">',
  '<input type="datetime-local">',
  '<input type="month">',
  '<input type="week">',
  "<input>",
  "<textarea></textarea>",
  "<select><option>Day</option></select>",
  '<div contenteditable="true"></div>',
  '<div class="ProseMirror" contenteditable="true"><p></p></div>',
  '<input class="key-in">',
  '<input class="rename-in">',
  '<input class="vform-name">',
];

/** Fields the app designs larger than 16px keep their size. */
const LARGER_FIELDS: Array<[markup: string, px: number]> = [
  ['<div class="modal"><input class="title-in"></div>', 18],
  ['<div class="rq-num-field"><input type="number"></div>', 18],
  ['<div class="issue"><h1 class="issue-title"><textarea></textarea></h1></div>', 21],
];

let browser: Browser;
let page: Page;

before(async () => {
  const { chromium: driver } = await playwright();
  browser = await driver.launch({ executablePath: chromium(), args: ["--no-sandbox", `--blink-settings=${TOUCH}`] });
  const context = await browser.newContext({ viewport: PHONE, isMobile: true, hasTouch: true });
  page = await context.newPage();
  await page.setContent(`<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1" /><style>${stylesheets(WEB).join("\n")}</style></head><body></body></html>`);
  // The rule under test is scoped to touch: a page that is not touch proves nothing.
  assert.equal(await page.evaluate(() => matchMedia("(pointer:coarse)").matches), true);
});
after(async () => {
  await browser?.close();
});

/** Puts each markup in the page, and returns the computed font size of the first element of each. */
async function fontSizes(markups: string[]): Promise<number[]> {
  await page.evaluate((html) => {
    document.body.innerHTML = html;
  }, markups.join(""));
  return page.evaluate(() =>
    [...document.body.children].map((el) => {
      const field = el.matches("input,textarea,select,[contenteditable]") ? el : el.querySelector("input,textarea,select,[contenteditable]");
      return parseFloat(getComputedStyle(field!).fontSize);
    }),
  );
}

test("every field that raises a keyboard is at least 16px on a touch screen", async () => {
  const sizes = await fontSizes(FIELDS);
  const short = FIELDS.map((markup, i) => (sizes[i]! < MIN_TOUCH_PX ? `${markup} is ${sizes[i]}px` : null)).filter(Boolean);
  assert.deepEqual(short, []);
});

test("a field the app designs larger than 16px keeps its size", async () => {
  const sizes = await fontSizes(LARGER_FIELDS.map(([markup]) => markup));
  LARGER_FIELDS.forEach(([markup, px], i) => assert.equal(sizes[i], px, markup));
});
