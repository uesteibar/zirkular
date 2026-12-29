// A signed-in page of the web app, in the Chromium of this machine.
import { existsSync, mkdirSync } from "node:fs";
import { delimiter, join } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";
import type { Page } from "playwright-core";
import { isKey, ROOT, run, say, TIMEZONE, type Env } from "./server.ts";

const NAMES = ["chromium", "chromium-browser", "google-chrome", "google-chrome-stable"];
const MAC = ["/Applications/Google Chrome.app/Contents/MacOS/Google Chrome", "/Applications/Chromium.app/Contents/MacOS/Chromium"];
const LOAD_MS = 10_000;
const QUIET_MS = 150;
const DESKTOP = { width: 1440, height: 900 };
const PHONE = { width: 390, height: 844 };
/** Headless Chromium ignores the emulation of hover and pointer; these settings are read. */
const MOUSE = "primaryHoverType=2,availableHoverTypes=2,primaryPointerType=4,availablePointerTypes=4";
export const TOUCH = "primaryHoverType=1,availableHoverTypes=1,primaryPointerType=2,availablePointerTypes=2";

export function chromium() {
  const named = process.env.ZK_CHROMIUM;
  const path = named ?? [...(process.env.PATH ?? "").split(delimiter).flatMap((d) => NAMES.map((n) => join(d, n))), ...MAC].find((f) => existsSync(f));
  if (!path || !existsSync(path))
    throw new Error(named ? `ZK_CHROMIUM names ${named}, which is not there` : "no Chromium or Chrome here: install the chromium package, or name one with ZK_CHROMIUM=/path/to/chrome");
  return path;
}

export async function playwright() {
  if (!existsSync(join(import.meta.dirname, "node_modules/playwright-core"))) {
    say("installing playwright-core...");
    run("npm", ["ci"], import.meta.dirname);
  }
  return import("playwright-core");
}

/** `ZIR-1`, `inbox` or `/zirkular/inbox`: the path of a page of the demo workspace. */
function pathOf(env: Env, place: string) {
  if (isKey(place)) return `/${env.slug}/issue/${place}`;
  const path = place.replace(/^\//, "");
  return path === env.slug || path.startsWith(`${env.slug}/`) ? `/${path}` : `/${env.slug}/${path}`;
}

async function labels(page: Page) {
  const all = await page.locator("button:visible, a:visible, [role]:visible").evaluateAll((els) =>
    els.map((e) => e.getAttribute("aria-label") || (e as HTMLElement).innerText.trim().split("\n")[0]));
  return [...new Set(all.filter(Boolean))].join(" | ");
}

/** A signed-in page. `as` is a first name in lower case; the default is the first person, an admin. */
export async function open(env: Env, { as = Object.keys(env.people)[0]!, phone = false, dark = false } = {}) {
  const person = env.people[as];
  if (!person) throw new Error(`no person is called ${as}: there are ${Object.keys(env.people).join(", ")}`);
  const { chromium: driver } = await playwright();
  const browser = await driver.launch({ executablePath: chromium(), args: ["--no-sandbox", `--blink-settings=${phone ? TOUCH : MOUSE}`] });
  const context = await browser.newContext({
    baseURL: env.base, viewport: phone ? PHONE : DESKTOP, isMobile: phone, hasTouch: phone,
    colorScheme: dark ? "dark" : "light", serviceWorkers: "block", locale: "en-GB", timezoneId: TIMEZONE,
  });
  const at = person.cookie.indexOf("=");
  await context.addCookies([{ name: person.cookie.slice(0, at), value: person.cookie.slice(at + 1), url: env.base }]);
  const page = await context.newPage();

  /** Console errors, failed requests and exceptions, as they came. */
  const bad: string[] = [];
  let loading = 0;
  page.on("console", (m) => { if (m.type() === "error") bad.push(`console: ${m.text()}`); });
  page.on("pageerror", (e) => bad.push(`exception: ${e.message}`));
  page.on("response", (r) => { if (r.status() >= 400) bad.push(`${r.status()} ${r.request().method()} ${r.url()}`); });
  const counted = (url: string) => !url.includes("/api/sync");
  page.on("request", (r) => { if (counted(r.url())) loading++; });
  page.on("requestfinished", (r) => { if (counted(r.url())) loading--; });
  page.on("requestfailed", (r) => { if (counted(r.url())) loading--; bad.push(`failed ${r.method()} ${r.url()}: ${r.failure()?.errorText}`); });

  /** Waits until nothing has been loading for a moment. */
  const settle = async () => {
    for (let quiet = 0, end = Date.now() + LOAD_MS; quiet < QUIET_MS && Date.now() < end; await sleep(30)) quiet = loading > 0 ? 0 : quiet + 30;
    await page.evaluate(() => document.fonts.ready.then(() => null));
  };
  return {
    page,
    bad,
    /** Opens an issue key or a route, and throws when the app has no such page. */
    async go(place: string) {
      const path = pathOf(env, place);
      await page.goto(path);
      await page.locator("main .content").first().waitFor({ timeout: LOAD_MS }).catch(() => {
        throw new Error(`${path} did not load. ${bad.join("\n")}`);
      });
      await settle();
      if (await page.getByRole("heading", { name: "Nothing here" }).isVisible()) throw new Error(`the app has no page ${path}`);
    },
    /** Waits until this text is on the page. */
    async waitFor(text: string) {
      await page.getByText(text).filter({ visible: true }).first().waitFor({ timeout: LOAD_MS }).catch(() => {
        throw new Error(`"${text}" did not come`);
      });
      await settle();
    },
    /** Presses what has this label or text, and says what there is when nothing has. */
    async click(label: string) {
      const exact = { exact: true };
      const target = page.getByRole("button", { name: label, ...exact }).or(page.getByLabel(label, exact)).or(page.getByTitle(label, exact))
        .or(page.getByText(label, exact)).filter({ visible: true }).first();
      await target.waitFor({ timeout: LOAD_MS / 2 }).catch(async () => {
        throw new Error(`nothing is called "${label}". On the page: ${await labels(page)}`);
      });
      await (phone ? target.tap() : target.click());
      await settle();
    },
    /** One picture in `target/pr/`, or at a path of your own. */
    async shot(name: string) {
      const file = name.includes("/") ? name : join(ROOT, "target/pr", `${name}.png`);
      mkdirSync(join(file, ".."), { recursive: true });
      await page.screenshot({ path: file });
      return file;
    },
    /** How many pixels the page is wider than the screen. */
    overflow: () => page.evaluate(() => document.documentElement.scrollWidth - innerWidth),
    close: () => browser.close(),
  };
}
