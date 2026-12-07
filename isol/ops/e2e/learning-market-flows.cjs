const assert = require("node:assert/strict");
const { randomInt, randomUUID } = require("node:crypto");
const { mkdirSync } = require("node:fs");
const { join } = require("node:path");
const { chromium, webkit } = require("playwright");

const origin = new URL(process.env.ISOL_E2E_BASE_URL ?? "http://127.0.0.1:41810");
const artifacts = process.env.ISOL_E2E_ARTIFACTS;
assert.equal(process.env.ISOL_E2E_ISOLATED, "1", "Run only against a disposable copy of iSOL.");
assert.equal(origin.hostname, "127.0.0.1");
assert.notEqual(origin.port, "41800", "Refusing to use the normal deployment's port.");
const accountInfo = "940652";
const localDate = new Intl.DateTimeFormat("sv-SE", {
  timeZone: "Asia/Seoul", year: "numeric", month: "2-digit", day: "2-digit",
}).format(new Date());
const [localYear, localMonth] = localDate.split("-").map(Number);
const nextMonthDate = new Date(Date.UTC(localYear, localMonth, 12)).toISOString().slice(0, 10);
const dateLabel = new Intl.DateTimeFormat("ko-KR", { timeZone: "UTC", year: "numeric", month: "long", day: "numeric" });
const spendPath = "/v2/activity/calendar";
const goalPath = "/v2/education/goals";
const investPath = "/v2/simulation";
const symbols = [{ id: "KR:KRX:451060", name: "1Q K200액티브", currency: "KRW" },
  { id: "US:AX:SPY", name: "SPDR S&P 500 ETF", currency: "USD" }];

const button = (page, name) => page.getByRole("button", { name, exact: true });
const label = (page, name) => page.getByLabel(name, { exact: true });
const heading = (page, name) => page.getByRole("heading", { name, exact: true });
const go = (page, role, route) => page.goto(new URL("/" + role + route, origin).href);
const getText = (page, text) => page.getByText(text, { exact: true }).waitFor();
const accountView = (token, role, child) => request(token, role, investPath + "/account" + (child ? "?childId=" + child : ""));

async function request(token, role, endpoint, options = {}) {
  const { method = "GET", payload, status = 200, headers = {} } = options;
  const response = await fetch(new URL("/api/" + role + endpoint, origin), {
    method,
    signal: AbortSignal.timeout(15_000),
    headers: { "Content-Type": "application/json", ...headers, ...(token ? { Authorization: token } : {}) },
    body: payload === undefined ? undefined : JSON.stringify(payload),
  });
  const wire = await response.text();
  const context = role + " " + method + " " + endpoint;
  const envelope = wire ? JSON.parse(wire) : null;
  const expected = Array.isArray(status) ? status : [status];
  assert.ok(expected.includes(response.status), context + ": " + (envelope?.error?.message ?? wire ?? "unexpected status"));
  if (response.ok || envelope) assert.equal(envelope?.success, response.ok, context);
  return { data: envelope?.response, token: response.headers.get("authorization") };
}

async function enroll(role, name) {
  let phoneNum;
  for (let attempt = 0; attempt < 30; attempt++) {
    const candidate = "010-0000-" + randomInt(7000, 7200);
    if ((await request(null, role, "/auth/useful-phone", { method: "POST", status: [200, 409], payload: { phoneNum: candidate } })).data) {
      phoneNum = candidate;
      break;
    }
  }
  assert.ok(phoneNum, "No unused test phone number remained.");
  await request(null, role, "/auth/join", {
    method: "POST", payload: { name, phoneNum, birthDate: "2012-02-29", profileId: 1, accountInfo },
  });
  const result = await request(null, role, "/auth/login", { method: "POST", payload: { phoneNum, accountInfo } });
  assert.ok(Number.isSafeInteger(result.data.sn));
  return { phoneNum, name, id: result.data.sn, token: result.token };
}

async function openUser(browser, role, fixture, widths) {
  const context = await browser.newContext({ viewport: { width: widths, height: 880 }, timezoneId: "Asia/Seoul" });
  const page = await context.newPage();
  page.setDefaultTimeout(10_000);
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  await go(page, role, "/login");
  await label(page, "전화번호").fill(fixture.phoneNum);
  await label(page, "비밀번호").fill(accountInfo);
  await button(page, "로그인").click();
  await page.waitForURL(new URL("/" + role + "/", origin).href);
  return { context, page, errors };
}

async function evidence(page, name) {
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), name + " has horizontal overflow");
  if (artifacts) {
    mkdirSync(artifacts, { recursive: true });
    await page.screenshot({ path: join(artifacts, name + "-" + page.viewportSize().width + ".png"), fullPage: true, animations: "disabled" });
  }
}

async function goals(childPage, parentPage, child, guardian) {
  await go(childPage, "child", "/education/goals/new");
  await label(childPage, "목표 이름").fill("검증용 저축 목표");
  await label(childPage, "목표 금액 (원)").pressSequentially("60000");
  assert.equal(await label(childPage, "목표 금액 (원)").inputValue(), "60,000");
  await label(childPage, "이미 모은 돈 (원)").fill("12000");
  await label(childPage, "매주 모을 돈 (원)").fill("6000");
  const goalDate = childPage.getByRole("button", { name: /원하는 목표일/ });
  const goalCalendar = childPage.getByRole("dialog", { name: "목표일 선택" });
  await goalDate.click();
  await button(goalCalendar, "다음 달").click();
  await goalCalendar.locator(".react-datepicker__day--012:not(.react-datepicker__day--outside-month)").click();
  await evidence(childPage, "child-goal-date-calendar");
  await childPage.keyboard.press("Escape");
  await goalCalendar.waitFor({ state: "hidden" });
  assert.match(await goalDate.textContent(), /목표일 정하기/);
  await goalDate.press("Enter");
  await label(goalCalendar, "날짜 직접 입력").fill(nextMonthDate.replaceAll("-", ""));
  await button(goalCalendar, "확인").click();
  await goalCalendar.waitFor({ state: "hidden" });
  assert.ok((await goalDate.textContent()).includes(dateLabel.format(new Date(nextMonthDate))));
  await button(childPage, "목표 검토").click();
  assert.equal((await request(child.token, "child", goalPath)).data.length, 0);
  await button(childPage, "저축 목표 저장").click();
  await heading(childPage, "검증용 저축 목표").waitFor();
  const [goal] = (await request(child.token, "child", goalPath)).data;
  assert.equal(goal.targetWon, 60000);
  assert.equal(goal.targetDate, nextMonthDate);
  assert.equal(goal.shared, false);
  const sharedUrl = goalPath + "?childId=" + child.id;
  assert.deepEqual((await request(guardian.token, "parent", sharedUrl)).data, []);

  await label(childPage, "사고 싶은 것의 가격 (원)").fill("4500");
  await label(childPage, "이번 주 따로 쓸 돈 (원)").fill("2000");
  await childPage.getByRole("radio", { name: "기다리기", exact: true }).check();
  await label(childPage, "왜 그렇게 골랐나요?").fill("다음 주까지 기다려요.");
  await button(childPage, "선택 검토").click();
  await button(childPage, "선택과 이유 저장").click();
  await heading(childPage, "검증용 저축 목표").waitFor();
  await getText(childPage, "다음 주까지 기다려요.");
  const decisionsPath = goalPath + "/" + goal.id + "/decisions";
  assert.equal((await request(child.token, "child", decisionsPath)).data[0].priceWon, 4500);
  await request(guardian.token, "parent", decisionsPath, { status: 403 });

  await childPage.getByRole("link", { name: "목표 고치기", exact: true }).click();
  assert.equal(await label(childPage, "목표 금액 (원)").inputValue(), "60,000");
  await childPage.getByRole("checkbox", { name: "보호자와 목표 공유" }).check();
  await button(childPage, "목표 저장").click();
  await heading(childPage, "검증용 저축 목표").waitFor();
  await go(parentPage, "parent", "/education/goals");
  await heading(parentPage, "검증용 저축 목표").waitFor();
  for (const [page, name] of [[childPage, "목표 달성도"], [parentPage, "검증용 저축 목표 진행률"]]) {
    const progress = page.getByRole("progressbar", { name });
    assert.deepEqual(await progress.evaluate(({ value, max }) => [value, max]), [12000, 60000]);
    await getText(page, "12,000원");
    await getText(page, "목표 60,000원");
  }
  assert.equal(await parentPage.getByText("다음 주까지 기다려요.", { exact: true }).count(), 0);
  await evidence(parentPage, "parent-shared-goal");
  await evidence(childPage, "child-goal");
  await childPage.getByRole("link", { name: "목표 고치기", exact: true }).click();
  await childPage.getByRole("checkbox", { name: "목표 잠시 쉬기" }).check();
  await button(childPage, "목표 저장").click();
  await getText(childPage, "공유 일시 중지 · 쉬는 목표");
  await parentPage.reload();
  await getText(parentPage, "현재 공유 중인 저축 목표가 없어요.");
  assert.equal((await request(child.token, "child", goalPath + "?archived=true")).data[0].id, goal.id);
  console.log("PASS goal create, decision, share, parent privacy and archive with database assertions");
}

async function calendar(childPage, parentPage, child, guardian) {
  await go(childPage, "child", "/activity/calendar");
  const openNew = button(childPage, "지출 기록");
  const openFromDay = button(childPage, "지출 추가");
  await openNew.click();
  await openNew.waitFor({ state: "hidden" });
  await openFromDay.waitFor({ state: "hidden" });
  await button(childPage, "닫기").click();
  await openNew.waitFor();
  await openFromDay.click();
  await openNew.waitFor({ state: "hidden" });
  await childPage.getByRole("button", { name: /지출 날짜/ }).click();
  const spendCalendar = childPage.getByRole("dialog", { name: "지출 날짜 선택" });
  await label(spendCalendar, "날짜 직접 입력").fill(nextMonthDate.replaceAll("-", ""));
  assert.equal(await button(spendCalendar, "확인").isDisabled(), true);
  await evidence(childPage, "child-spending-date-calendar");
  await button(spendCalendar, "달력 닫기").click();
  await label(childPage, "지출 금액 (원)").fill("12345");
  assert.equal(await label(childPage, "지출 금액 (원)").inputValue(), "12,345");
  await label(childPage, "메모 (선택)").fill("검증용 생활 지출");
  const createPath = spendPath + "/records";
  let releasePost;
  let submissions = 0;
  const waitBeforeSending = new Promise((resolve) => { releasePost = resolve; });
  await childPage.route(`**${createPath}`, async (route) => {
    if (route.request().method() === "POST") {
      submissions += 1;
      await waitBeforeSending;
    }
    await route.continue();
  });
  const created = childPage.waitForResponse((response) => response.request().method() === "POST" && response.url().endsWith(createPath));
  try {
    await button(childPage, "지출 저장").click();
    const saving = button(childPage, "저장 확인 중");
    await saving.waitFor();
    assert.equal(await saving.isDisabled(), true);
    assert.equal(await openNew.count(), 0);
    assert.equal(await openFromDay.count(), 0);
    await label(childPage, "메모 (선택)").evaluate((field) => field.form.requestSubmit());
  } finally {
    releasePost();
  }
  const createdResult = await created;
  assert.equal(createdResult.status(), 201, await createdResult.text());
  await childPage.unroute(`**${createPath}`);
  assert.equal(submissions, 1);
  await label(childPage, "메모 (선택)").waitFor({ state: "hidden" });
  await openNew.waitFor();
  await getText(childPage, "검증용 생활 지출");
  const itemsQuery = spendPath + "/items?date=" + localDate;
  const matches = (await request(child.token, "child", itemsQuery)).data.items.filter((item) => item.title === "검증용 생활 지출");
  assert.equal(matches.length, 1);
  const [first] = matches;
  assert.equal(Number(first.amount), 12345);
  await go(parentPage, "parent", "/activity/calendar");
  await heading(parentPage, child.name + "의 돈 캘린더").waitFor();
  const parentItems = (await request(guardian.token, "parent", itemsQuery + "&childId=" + child.id)).data.items;
  assert.ok(parentItems.every((item) => item.id !== first.id), "Parent must not read private spending.");
  await button(childPage, "검증용 생활 지출 수정").click();
  await openNew.waitFor({ state: "hidden" });
  await label(childPage, "지출 금액 (원)").fill("23456");
  await label(childPage, "메모 (선택)").fill("수정한 생활 지출");
  const changed = childPage.waitForResponse((response) => response.request().method() === "PUT" && response.url().endsWith("/records/" + first.id));
  await button(childPage, "지출 저장").click();
  const changedResult = await changed;
  assert.equal(changedResult.status(), 200, await changedResult.text());
  await label(childPage, "메모 (선택)").waitFor({ state: "hidden" });
  await getText(childPage, "수정한 생활 지출");
  await childPage.reload();
  await getText(childPage, "수정한 생활 지출");
  const updated = (await request(child.token, "child", itemsQuery)).data.items.find((item) => item.id === first.id);
  assert.equal(Number(updated.amount), 23456);
  await evidence(childPage, "child-calendar");
  await button(childPage, "수정한 생활 지출 삭제").click();
  await button(childPage, "기록 삭제 확정").click();
  await childPage.getByText("수정한 생활 지출", { exact: true }).waitFor({ state: "hidden" });
  assert.ok(!(await request(child.token, "child", itemsQuery)).data.items.some((item) => item.id === first.id));
  console.log("PASS spending date limits, single submission, create/edit/delete, reload persistence and guardian privacy");
}

async function marketChart(page, role, instrument) {
  await go(page, role, "/invest?view=market&instrument=" + encodeURIComponent(instrument.id));
  await heading(page, instrument.name).waitFor();
  await page.getByText("전일 대비", { exact: false }).first().waitFor();
  if (instrument.currency === "USD") {
    await page.getByText("애프터마켓", { exact: true }).waitFor();
  }
  await page.locator(".paper-market-detail canvas").first().waitFor();
  await button(page, role === "child" ? "분봉" : "1분봉").click();
  await page.locator(".paper-market-detail canvas").first().waitFor();
  await evidence(page, role + "-market-" + instrument.currency);
  await button(page, "호가").click();
  await page.getByRole("table", { name: "매도 호가" }).waitFor();
  await button(page, "차트").click();
}

async function exchange(page, currency, rawAmount, display) {
  await go(page, "child", "/invest?view=account#paper-fx");
  await label(page, "환전 방향").selectOption(currency);
  if (currency === "USD") {
    await label(page, "보내는 금액 (USD)").fill("1234.56");
    assert.equal(await label(page, "보내는 금액 (USD)").inputValue(), "1,234.56");
  }
  await label(page, "보내는 금액 (" + currency + ")").fill(rawAmount);
  assert.equal(await label(page, "보내는 금액 (" + currency + ")").inputValue(), display);
  const quoteRequest = page.waitForRequest((event) => event.method() === "POST" && event.url().endsWith(investPath + "/fx-quotes"));
  await button(page, "환전 견적 보기").click();
  assert.equal((await quoteRequest).postDataJSON().amount, rawAmount);
  const exchangeResponse = page.waitForResponse((response) => response.request().method() === "POST" && response.url().endsWith(investPath + "/exchanges"));
  await button(page, "모의 환전 확정").click();
  const receipt = await exchangeResponse;
  assert.equal(receipt.status(), 200, await receipt.text());
  await page.getByText(/환전 완료$/).waitFor();
}

async function market(childPage, parentPage, child, guardian, otherGuardian) {
  const getAccount = async () => (await accountView(child.token, "child")).data;
  await request(null, "child", "/v2/market/instruments", { status: 401 });
  const initial = await getAccount();
  const stocks = await request(child.token, "child", "/v2/market/instruments");
  assert.ok(stocks.data.some((item) => item.id === symbols[0].id), "Install the isolated market fixture first.");
  for (const instrument of symbols) {
    await marketChart(childPage, "child", instrument);
    await marketChart(parentPage, "parent", instrument);
  }
  for (const page of [childPage, parentPage]) {
    const sorting = page.getByRole("group", { name: "종목 정렬" });
    assert.equal(await button(sorting, "시가총액순").getAttribute("aria-pressed"), "true");
    const listRequest = page.waitForRequest((event) => {
      const url = new URL(event.url());
      return url.pathname.endsWith("/v2/market/instruments") && url.searchParams.get("sort") === "name";
    });
    await button(sorting, "종목명순").click();
    await listRequest;
    assert.equal(new URL(page.url()).searchParams.get("sort"), "name");
  }
  await exchange(childPage, "KRW", "280000", "280,000");
  await exchange(childPage, "USD", "10.25", "10.25");
  const afterExchange = await getAccount();
  assert.equal(afterExchange.exchanges.length, 2);
  assert.equal(Number(afterExchange.balances.find((item) => item.currency === "USD").available), 189.75);
  assert.equal(Number(afterExchange.balances.find((item) => item.currency === "KRW").available),
    Number(initial.balances.find((item) => item.currency === "KRW").available) - 280000 + 14350);

  const policy = { childSn: child.id, baseRate: 3.5, investLimit: 0, loanLimit: 0 };
  await request(guardian.token, "parent", "/users/child-manage", { method: "PUT", payload: policy });
  await request(child.token, "child", investPath + "/order-previews", {
    method: "POST", payload: { instrumentId: symbols[0].id, side: "BUY", quantity: 1 }, status: 409,
  });
  await request(guardian.token, "parent", "/users/child-manage", {
    method: "PUT", payload: { ...policy, investLimit: 100 },
  });
  await request(child.token, "child", investPath + "/order-previews", {
    method: "POST", payload: { instrumentId: symbols[0].id, side: "BUY", quantity: 2, limitPrice: "25940" }, status: 409,
  });

  for (const [instrument, confirm] of [[symbols[0], true], [symbols[1], false], [symbols[1], true]]) {
    await go(childPage, "child", "/invest?view=market&instrument=" + encodeURIComponent(instrument.id));
    await heading(childPage, instrument.name).waitFor();
    await button(childPage, "호가").click();
    const domestic = instrument.currency === "KRW";
    const price = domestic ? "25941" : "95.25";
    const quantity = domestic ? 2 : 1;
    const ask = childPage.getByRole("table", { name: "매도 호가" }).getByRole("button", { name: /이하로 매수$/ });
    await ask.nth(domestic ? 1 : 0).click();
    assert.equal(await ask.nth(domestic ? 1 : 0).getAttribute("aria-pressed"), "true");
    await label(childPage, "수량 (주)").fill(String(quantity));
    const [preview] = await Promise.all([
      childPage.waitForResponse((response) => response.request().method() === "POST" && response.url().endsWith(investPath + "/order-previews")),
      button(childPage, "모의 주문 검토").click(),
    ]);
    assert.equal(preview.status(), 200, await preview.text());
    assert.deepEqual(preview.request().postDataJSON(), { instrumentId: instrument.id, side: "BUY", quantity, limitPrice: price });
    assert.equal((await preview.json()).response.limitPrice, price);
    const guardianPicker = childPage.getByRole("group", { name: "승인을 요청할 보호자" });
    const recipient = guardianPicker.getByRole("radio", { name: /검증보호자|교육보호자/ });
    await recipient.waitFor({ state: "attached" });
    assert.equal(await guardianPicker.locator("select").count(), 0);
    if (domestic) {
      assert.equal(await recipient.isChecked(), true);
      await evidence(childPage, "child-order-guardian-card");
    } else {
      assert.equal(await guardianPicker.getByRole("radio").count(), 2);
      assert.equal(await button(childPage, "보호자에게 요청").isDisabled(), true);
      await recipient.locator("..").click();
      assert.equal(await recipient.isChecked(), true);
      if (!confirm) await evidence(childPage, "child-order-two-guardians");
    }
    const result = childPage.waitForResponse((response) => response.request().method() === "POST" && response.url().endsWith(investPath + "/orders"));
    await button(childPage, "보호자에게 요청").click();
    const { response: order } = await (await result).json();
    assert.equal(order.status, "AWAITING_APPROVAL");
    assert.equal(order.instrumentId, instrument.id);
    assert.equal(order.limitPrice, price);
    await go(parentPage, "parent", "/notification");
    const approvalNotice = parentPage.getByRole("region", { name: /처리할 요청/ }).getByRole("link", { name: /모의투자 매수 승인을 요청했어요/ });
    await approvalNotice.click();
    await parentPage.waitForURL((url) => url.pathname === "/parent/invest" && url.searchParams.get("orderId") === order.id);
    const childPicker = parentPage.getByRole("region", { name: "조회 자녀" });
    await childPicker.getByText(child.name, { exact: true }).waitFor();
    const childOption = childPicker.getByRole("button", { name: child.name, exact: true });
    if (await childOption.isVisible()) await childOption.click();
    await parentPage.getByText("매수 상한", { exact: false }).first().waitFor();
    await button(parentPage, confirm ? "승인" : "거절").click();
    await button(parentPage, confirm ? "승인 확인" : "거절 확인").click();
    await getText(parentPage, confirm ? "결과 · 모의 체결" : "결과 · 거절");
    const updated = (await request(child.token, "child", investPath + "/orders/" + order.id)).data;
    assert.equal(updated.status, confirm ? "FILLED" : "REJECTED");
    if (domestic) {
      assert.equal(updated.total, "51881");
      const linked = await request(child.token, "child", "/users", {
        method: "POST", payload: { phoneNum: otherGuardian.phoneNum, parentsAlias: "다른보호자" },
      });
      child.token = linked.token ?? child.token;
    }
  }

  await go(childPage, "child", "/invest?view=market&instrument=" + encodeURIComponent(symbols[0].id));
  await button(childPage, "호가").click();
  await childPage.getByRole("table", { name: "매수 호가" }).getByRole("button", { name: /이상으로 매도$/ }).nth(1).click();
  await label(childPage, "수량 (주)").fill("2");
  await button(childPage, "모의 주문 검토").click();
  await button(childPage, "모의 주문 확정").click();
  await childPage.getByText(/모의 체결 · 1Q K200액티브/).waitFor();
  const final = await getAccount();
  assert.equal(final.orders.filter((order) => order.status === "FILLED").length, 3);
  assert.equal(final.orders.filter((order) => order.status === "REJECTED").length, 1);
  assert.equal(final.orders.find((order) => order.side === "SELL").limitPrice, "25938");
  assert.equal(final.positions.some((position) => position.instrumentId === symbols[0].id), false);
  const guardianAccount = (await accountView(guardian.token, "parent", child.id)).data;
  assert.equal(guardianAccount.orders.length, final.orders.length);
  for (const [page, role] of [[childPage, "child"], [parentPage, "parent"]]) {
    await go(page, role, "/invest?view=account");
    const holding = page.getByRole("link", { name: symbols[1].name + " 시세 보기", exact: true });
    await holding.waitFor();
    const bounds = await holding.boundingBox();
    assert.ok(bounds && bounds.height >= 44);
    await evidence(page, role + "-investment-holdings");
    await holding.click();
    await heading(page, symbols[1].name).waitFor();
    const query = new URL(page.url()).searchParams;
    assert.equal(query.get("view"), "market");
    assert.equal(query.get("instrument"), symbols[1].id);
    if (role === "parent") assert.equal(query.get("childId"), String(child.id));
  }
  await go(parentPage, "parent", "/invest?view=activity");
  await parentPage.getByText(/1Q K200액티브/).first().waitFor();
  await go(childPage, "child", "/invest?view=activity");
  await childPage.getByText(/1Q K200액티브/).first().waitFor();
  await go(childPage, "child", "/activity/calendar");
  await button(childPage, "모의투자").click();
  await childPage.getByText(/모의 환전/).first().waitFor();
  await go(parentPage, "parent", "/activity/calendar");
  await button(parentPage, "모의투자").click();
  await parentPage.getByText(/모의 환전/).first().waitFor();
  await evidence(parentPage, "parent-calendar-investment");
  console.log("PASS KR/US chart and order book, both FX directions, first BUY approval/rejection, SELL, child/guardian transaction and calendar reads");
}

async function practice(browser) {
  const context = await browser.newContext({ viewport: { width: 320, height: 800 } });
  const page = await context.newPage();
  const apiRequests = [];
  page.on("request", (request) => { if (request.url().includes("/api/")) apiRequests.push(request.url()); });
  await go(page, "child", "/education/practice");
  await heading(page, "생활 금융 연습").waitFor();
  for (const choices of [
    ["필요와 선택", "버스비를 따로 두고 과자는 다음에 사요", "1,600원"],
    ["거스름돈", "3,650원", "150원"],
    ["단위 가격", "400g 묶음", "5자루 묶음"],
    ["구독", "13,500원", "금요일이 지나기 전에 해지 조건을 확인해요"],
    ["낯선 결제 요청", "송금을 멈추고 아는 번호로 친구와 확인해요", "입력을 멈추고 보호자에게 사이트를 보여줘요"],
  ]) {
    await button(page, choices[0]).click();
    await button(page, choices[1]).click();
    await page.getByRole("status").getByText("같이 확인해요").waitFor();
    await button(page, "비슷한 상황 풀어 보기").click();
    await button(page, choices[2]).click();
    await page.getByRole("status").getByText("같이 확인해요").waitFor();
    await button(page, "다시 고르기").click();
    assert.equal(await page.getByRole("status").count(), 0);
  }
  await evidence(page, "public-practice");
  assert.deepEqual(apiRequests, []);
  await context.close();
  console.log("PASS all 10 public practice scenarios, feedback and retry without API calls");
}

async function main() {
  const engine = process.env.ISOL_E2E_BROWSER === "webkit" ? webkit : chromium;
  const browser = await engine.launch();
  try {
    await practice(browser);
    const [child, guardian] = await Promise.all([enroll("child", "교육자녀"), enroll("parent", "교육보호자")]);
    const otherGuardian = await enroll("parent", "다른보호자");
    const linked = await request(child.token, "child", "/users", {
      method: "POST", payload: { phoneNum: guardian.phoneNum, parentsAlias: "검증보호자" },
    });
    child.token = linked.token ?? child.token;
    const childWidth = Number(process.env.ISOL_E2E_CHILD_WIDTH || 320);
    const parentWidth = Number(process.env.ISOL_E2E_PARENT_WIDTH || 1440);
    const [childUser, parentUser] = await Promise.all([openUser(browser, "child", child, childWidth), openUser(browser, "parent", guardian, parentWidth)]);
    await button(parentUser.page, child.name).first().click();
    await goals(childUser.page, parentUser.page, child, guardian);
    await calendar(childUser.page, parentUser.page, child, guardian);
    await market(childUser.page, parentUser.page, child, guardian, otherGuardian);
    assert.deepEqual(childUser.errors, []);
    assert.deepEqual(parentUser.errors, []);
  } finally {
    await browser.close();
  }
}

main().catch((error) => { console.error(error); process.exitCode = 1; });
