const assert = require("node:assert/strict");
const { mkdirSync, writeFileSync } = require("node:fs");
const { join } = require("node:path");
const { chromium, webkit } = require("playwright");

const origin = new URL(process.env.ISOL_E2E_BASE_URL ?? "http://127.0.0.1:41810");
const artifacts = process.env.ISOL_E2E_ARTIFACTS;
const include = process.env.ISOL_E2E_ROUTE_MATCH ? new RegExp(process.env.ISOL_E2E_ROUTE_MATCH) : null;
const widths = (process.env.ISOL_E2E_ROUTE_WIDTHS ?? "320,1440").split(",").map(Number);
const pin = process.env.ISOL_E2E_ROUTE_PIN;
const phones = { child: process.env.ISOL_E2E_ROUTE_CHILD_PHONE, parent: process.env.ISOL_E2E_ROUTE_PARENT_PHONE };
assert.equal(process.env.ISOL_E2E_ISOLATED, "1", "Use existing fixtures in a disposable iSOL deployment.");
assert.equal(origin.hostname, "127.0.0.1");
assert.notEqual(origin.port, "41800");
assert.ok(pin && phones.child && phones.parent, "Set the synthetic fixture PIN and both phone numbers.");

const common = ["/", "/notification", "/activity/calendar", "/mypage", "/account/history", "/account/select",
  "/account/complete", "/loan/main", "/loan/history", "/loan/credit", "/mission", "/mission/history",
  "/mission/create", "/invest", "/invest?view=market", "/invest?view=account", "/invest?view=activity",
  "/invest/history", "/invest/tradehistory", "/invest/investhistory"];
const childRoutes = [...common, "/education/practice", "/education/goals", "/education/goals/new", "/mypage/member",
  "/allowance/regular", "/allowance/irregular", "/allowance/irregular/create", "/allowance/irregular/history",
  "/mission/amount", "/mission/member", "/loan/who", "/loan/complete"];
const parentRoutes = [...common, "/education/goals", "/allowance", "/allowance/registration", "/allowance/update",
  "/allowance/history", "/account/money", "/account/send"];
const aliases = {
  child: [
    ["/allowance/history", "/account/history"], ["/account/simulation", "/invest?view=account"],
    ...["start", "trading", "member", "suggest", "send", "stocklist"].map((path) => ["/invest/" + path, "/invest"]),
  ],
  parent: [["/invest/start", "/invest?view=market"], ["/invest/stocklist", "/invest?view=market"]],
};
const missingDraft = {
  child: [
    ["/account/money", "/account/select"], ["/account/send", "/account/select"],
    ["/allowance/irregular/review", "/allowance/irregular/create"],
    ["/education/goals/new/review", "/education/goals/new"], ["/mission/complete", "/mission"],
    ...["money", "period", "message", "review"].map((path) => ["/loan/" + path, "/loan/who"]),
  ],
  parent: [["/mission/create/complete", "/mission"]],
};
const roleName = { child: "자녀", parent: "보호자" };

function url(role, route) {
  return new URL(`/${role}${route}`, origin).href;
}

function resourcePath(role, path) {
  return new URL(`/api/${role}${path}`, origin).href;
}

async function authenticate(page, role) {
  await page.goto(url(role, "/login"));
  await page.getByLabel("전화번호", { exact: true }).fill(phones[role]);
  await page.getByLabel("비밀번호", { exact: true }).fill(pin);
  await page.getByRole("button", { name: "로그인", exact: true }).click();
  await page.waitForURL(url(role, "/"));
  const cookie = (await page.context().cookies()).find(({ name }) => name === `isol-${role}-accessToken`);
  assert.ok(cookie, `Missing ${role} access cookie`);
  return cookie.value;
}

async function resource(context, role, token, path) {
  const result = await context.request.get(resourcePath(role, path), {
    headers: { Authorization: token.startsWith("Bearer ") ? token : `Bearer ${token}` },
  });
  if (!result.ok()) return null;
  const data = await result.json();
  return data.success ? data.response : null;
}

async function fixtureDetails(context, role, token) {
  const [family, loans, plans, allowanceRequests, missionsPending, missionsOngoing, goals, archivedGoals] = await Promise.all(
    (role === "child" ? ["/users/my-family", "/loan", "/v2/allowance-plans", "/v2/allowance/requests",
      "/missions/pending", "/missions/ongoing", "/v2/education/goals", "/v2/education/goals?archived=true"] : ["/users/my-family"])
      .map((path) => resource(context, role, token, path)),
  );
  const loan = loans?.find(({ status }) => status === 3) ?? loans?.[0];
  const loanDetail = loan ? await resource(context, role, token, `/v2/loans/${loan.id}`) : null;
  return {
    family: family ?? [],
    loan: loan?.id,
    repayment: loanDetail?.repayments?.[0]?.id,
    plan: plans?.find(({ status }) => status === "ACTIVE")?.planId ?? plans?.[0]?.planId,
    allowance: allowanceRequests?.[0]?.id,
    mission: process.env.ISOL_E2E_ROUTE_MISSION_ID ?? missionsPending?.[0]?.id ?? missionsOngoing?.[0]?.id,
    goal: goals?.[0]?.id ?? archivedGoals?.[0]?.id,
  };
}

async function inventory({ role, page, routes, width, reports, issues, engineName, session }) {
  const pageErrors = [];
  const apiErrors = new Set();
  const onError = (error) => pageErrors.push(error.message);
  const onResponse = (response) => {
    const destination = new URL(response.url());
    const status = response.status();
    if (destination.origin === origin.origin && destination.pathname.startsWith("/api/")
        && status >= 400 && response.request().method() === "GET") {
      apiErrors.add(`${status} ${destination.pathname}`);
    }
  };
  page.on("pageerror", onError);
  page.on("response", onResponse);
  try {
    for (const route of routes) {
      const [path, end = path] = Array.isArray(route) ? route : [route];
      if (include && !include.test(path)) continue;
      pageErrors.length = 0;
      apiErrors.clear();
      const key = `${engineName}-${role}-${width}-${session}-${path === "/" ? "home" : path.slice(1).replace(/[^a-z0-9_-]+/gi, "-")}`;
      let title, heading, viewportOverflow, skeletons, largestEmptyIllustration;
      try {
        const response = await page.goto(url(role, path), { waitUntil: "domcontentloaded" });
        assert.ok(response?.ok(), `Document failed with HTTP ${response?.status()}`);
        await page.waitForURL((value) => `${value.pathname}${value.search}` === `/${role}${end}`);
        await page.waitForFunction((suffix) => document.title.endsWith(suffix), `iSOL ${roleName[role]}`);
        title = await page.title();
        assert.match(title, /^.+ · iSOL /, "Missing route-specific document title");
        await page.getByRole("heading", { level: 1 }).first().waitFor({ timeout: 3000 });
        heading = await page.getByRole("heading", { level: 1 }).first().innerText();
        if (path === "/visual-scan-unmatched") {
          assert.match(heading, /찾을 수 없어요/);
        } else {
          assert.equal(await page.locator("#isol-route-error").count(), 0, "React Router rendered the error boundary.");
        }
        if (/^\/invest\/(history|tradehistory|investhistory)$/.test(path)) {
          const back = page.getByRole("link", { name: "모의투자", exact: true });
          assert.equal(await back.getAttribute("href"), `/${role}/invest`);
        }
        const loaders = page.locator(".isol-skeleton:visible");
        await page.evaluate(async () => {
          await document.fonts.ready;
          await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
        });
        await page.waitForFunction(() => ![...document.querySelectorAll(".isol-skeleton, [aria-busy='true'], [role='status']")].some((item) => {
          if (!item.getClientRects().length || getComputedStyle(item).visibility === "hidden") return false;
          return item.matches(".isol-skeleton, [aria-busy='true']")
            || /(?:확인(?:하는)?|불러오는|갱신하는) 중이에요\.?$/.test(item.textContent.trim());
        }), null, { timeout: 6000 });
        skeletons = await loaders.count();
        if (artifacts) await page.screenshot({ path: join(artifacts, key + ".png"), fullPage: true, animations: "disabled" });
        [viewportOverflow, largestEmptyIllustration] = await page.evaluate(() => [
          document.documentElement.scrollWidth - innerWidth,
          Math.max(0, ...Array.from(document.querySelectorAll("img[src*='/empty-']"), (image) => {
            const { width, height } = image.getBoundingClientRect();
            return Math.max(width, height);
          })),
        ]);
        assert.ok(viewportOverflow <= 1, `Document overflows by ${viewportOverflow}px`);
        assert.equal(skeletons, 0, "The screen was still showing a loading placeholder.");
        assert.ok(largestEmptyIllustration <= 100, `Empty illustration exceeds 100px: ${largestEmptyIllustration}px`);
        assert.ok([...apiErrors].every((entry) => !entry.includes("/proposal/invest/history/")), "Archived proposal list request failed");
        assert.deepEqual(pageErrors, []);
      } catch (error) {
        issues.push({ engineName, role, width, path, session, message: error.message.split("\n").slice(0, 5).join("\n") });
        if (artifacts) await page.screenshot({ path: join(artifacts, key + "-failure.png"), fullPage: true }).catch(() => {});
      }
      reports.push({ engine: engineName, width, role, path, end, title, heading, viewportOverflow, skeletons, largestEmptyIllustration, session,
        apiErrors: [...apiErrors], failed: issues.some((item) => item.engineName === engineName
          && item.role === role && item.width === width && item.path === path && item.session === session) });
    }
  } finally {
    page.off("pageerror", onError);
    page.off("response", onResponse);
  }
}

function detailRoutes(role, child, parent) {
  const skipped = [];
  const routes = [];
  function add(path, id, redirect) {
    if (id) {
      const route = path.replace(":id", encodeURIComponent(id));
      routes.push(redirect ? [route, redirect.replace(":id", encodeURIComponent(id))] : route);
    } else {
      skipped.push(path);
    }
  }
  for (const path of ["/loan/detail/:id", "/loan/detailOnGoing/:id"]) add(path, child.loan);
  add(role === "child" ? "/allowance/irregular/:id" : "/allowance/requests/:id", child.allowance);
  add(role === "child" ? "/allowance/regular/:id" : "/allowance/plans/:id/occurrences", child.plan);
  add("/account/complete/:id", process.env[`ISOL_E2E_ROUTE_${role.toUpperCase()}_TRANSFER`]);
  add("/invest/history/:id", process.env[`ISOL_E2E_ROUTE_${role.toUpperCase()}_PROPOSAL`]);
  add("/mission/request/receive/:id", child.mission);
  if (role === "child") {
    add("/mission/:id", child.mission);
    add("/mission/request/send/:id", child.mission);
    add("/education/goals/:id", child.goal);
    add("/education/goals/:id/edit", child.goal);
    add("/education/goals/:id/decisions/review", child.goal, "/education/goals/:id");
    if (child.loan) {
      add(`/loan/detail/${child.loan}/repayments/:id`, child.repayment);
      routes.push([`/loan/detail/${child.loan}/repay`, `/loan/detail/${child.loan}`]);
    } else {
      skipped.push("/loan/detail/:loanId/repayments/:repaymentId", "/loan/detail/:loanId/repay");
    }
  } else {
    add("/mypage/child/:id", parent.family[0]?.sn);
    add("/allowance/update/:id", child.plan);
    add("/mission/request/receive/:id/complete", child.mission);
  }
  return { routes, skipped };
}

async function main() {
  const engineName = process.env.ISOL_E2E_BROWSER === "webkit" ? "webkit" : "chromium";
  const browser = await (engineName === "webkit" ? webkit : chromium).launch();
  const reports = [], issues = [], writeAttempts = [], skipped = new Map();
  if (artifacts) mkdirSync(artifacts, { recursive: true });
  try {
    for (const width of widths) {
      const sessions = {};
      for (const role of ["child", "parent"]) {
        const context = await browser.newContext({ viewport: { width, height: 850 }, timezoneId: "Asia/Seoul", serviceWorkers: "block" });
        await context.route("**/api/**", (route) => {
          const request = route.request();
          const { pathname } = new URL(request.url());
          if (["GET", "HEAD", "OPTIONS"].includes(request.method()) || /\/auth\/(login|token)$/.test(pathname)) return route.continue();
          writeAttempts.push(`${role}:${request.method()} ${pathname}`);
          return route.abort();
        });
        const page = await context.newPage();
        page.setDefaultTimeout(5500);
        await inventory({ role, width, page, routes: ["/", "/signup", "/login", "/visual-scan-unmatched", ...(role === "child" ? ["/education/practice"] : [])],
          reports, issues, engineName, session: "guest" });
        const token = await authenticate(page, role);
        const details = await fixtureDetails(context, role, token);
        sessions[role] = { context, page, details };
      }
      const { details: child } = sessions.child;
      const { details: parent, page: parentPage } = sessions.parent;
      assert.ok(parent.family.length, "The guardian fixture must already have a linked child.");
      if (parent.family.length > 1) await parentPage.getByRole("button", { name: parent.family[0].name, exact: true }).first().click();
      for (const role of ["child", "parent"]) {
        const { page, context } = sessions[role];
        const details = detailRoutes(role, child, parent);
        skipped.set(role, details.skipped);
        const routes = [...(role === "child" ? childRoutes : parentRoutes), ...aliases[role], ...missingDraft[role], ...details.routes];
        await inventory({ role, width, page, routes, reports, issues, engineName, session: "signed-in" });
        await context.close();
      }
    }
  } finally {
    await browser.close();
    if (artifacts) writeFileSync(join(artifacts, `routes-${engineName}.json`), JSON.stringify({
      reports, issues, writeAttempts, skipped: Object.fromEntries(skipped),
    }, null, 2));
  }
  for (const width of widths) {
    for (const role of ["child", "parent"]) {
      const rows = reports.filter((item) => item.role === role && item.width === width);
      console.log(`${engineName} ${role} ${width}px: ${rows.filter((item) => !item.failed).length}/${rows.length} layouts passed`);
    }
  }
  console.log("Routes skipped without seeded details", Object.fromEntries(skipped));
  console.log("API errors seen by the read-only scan", [...new Set(reports.flatMap((item) => item.apiErrors))]);
  for (const issue of issues) console.error(issue);
  assert.deepEqual(writeAttempts, [], "A read-only route attempted a write.");
  assert.equal(issues.length, 0, "Some routes failed the visual scan.");
}

main().catch((error) => { console.error(error); process.exitCode = 1; });
