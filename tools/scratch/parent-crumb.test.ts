// A sub-issue's desktop row has the title and the parent on one line. The parent gives way first: the title is not cut
// while the parent still has room to give. The stylesheets of the web app, in Chromium.
// node --test tools/scratch/parent-crumb.test.ts   (needs Chromium; ZK_CHROMIUM names another one)
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Browser, Page } from "playwright-core";
import { chromium, playwright } from "./browser.ts";
import { stylesheets } from "./stylesheets.ts";

const PARENT = "Rework how the reference library imports shared collections and keeps them in sync";
const SHORT = "Fix sign in";
const LONG = "Show a clear message when a shared folder can no longer be reached during an import";
/** Enough for a few letters of the parent and its ellipsis, and no more. */
const STUB_PX = { min: 20, max: 60 };

let browser: Browser;
let page: Page;

before(async () => {
  const { chromium: driver } = await playwright();
  browser = await driver.launch({ executablePath: chromium(), args: ["--no-sandbox"] });
  page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  await page.setContent(`<!doctype html><html><head><style>${stylesheets()}</style></head><body></body></html>`);
});
after(async () => {
  await browser?.close();
});

/** A row's title column, `width` wide: whether the title is cut, and how much of the parent's title shows. */
async function row(title: string, width: number): Promise<{ cut: boolean; parent: number }> {
  await page.evaluate(
    (html) => {
      document.body.innerHTML = html;
    },
    `<div style="width:${width}px"><span class="r-title"><span class="r-text">${title}</span><span class="parent-crumb"><span class="sep">›</span><span class="pc-t">${PARENT}</span></span></span></div>`,
  );
  return page.evaluate(() => {
    const text = document.querySelector(".r-text")!;
    return { cut: text.scrollWidth > text.clientWidth, parent: document.querySelector(".pc-t")!.clientWidth };
  });
}

test("a short title is shown whole and the parent takes what is left", async () => {
  const { cut, parent } = await row(SHORT, 160);
  assert.equal(cut, false);
  assert.ok(parent >= STUB_PX.min, `the parent shows ${parent}px`);
});

test("a long title leaves the parent only a stub", async () => {
  const { cut, parent } = await row(LONG, 400);
  assert.equal(cut, true);
  assert.ok(parent >= STUB_PX.min && parent <= STUB_PX.max, `the parent shows ${parent}px`);
});
