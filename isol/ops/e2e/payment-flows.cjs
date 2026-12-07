const assert = require("node:assert/strict");
const { execFileSync } = require("node:child_process");
const { randomInt } = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const { chromium, webkit } = require("playwright");

const origin = new URL(process.env.ISOL_E2E_BASE_URL ?? "http://127.0.0.1:41810");
const runtime = process.env.ISOL_E2E_RUNTIME;
const project = process.env.ISOL_E2E_PROJECT ?? "isol-e2e-money";
const dockerContext = process.env.ISOL_E2E_DOCKER_CONTEXT ?? "colima-isol";
const artifacts = process.env.ISOL_E2E_ARTIFACTS;
assert.equal(process.env.ISOL_E2E_ISOLATED, "1", "Run only against a disposable copy of iSOL.");
assert.equal(origin.hostname, "127.0.0.1");
assert.notEqual(origin.port, "41800", "Refusing to use the normal deployment's port.");
assert.match(project, /^isol-e2e-[a-z0-9-]+$/);
assert.ok(runtime, "ISOL_E2E_RUNTIME must name the isolated Docker Compose directory.");

function sql(statement) {
  return execFileSync("docker", ["--context", dockerContext, "compose", "-p", project, "exec", "-T", "mysql", "sh",
    "-c", 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot --default-character-set=utf8mb4 --batch --skip-column-names'], {
    cwd: runtime, input: statement, encoding: "utf8", env: { ...process.env, ISOL_WEB_PORT: origin.port },
  }).trim();
}

const phone = () => `010-0066-${String(randomInt(10000)).padStart(4, "0")}`;
const accountInfo = "709463";
const amount = (value) => `${value.toLocaleString("ko-KR")}원`;

async function request(context, role, endpoint, options = {}) {
  const { method = "GET", data, token, status = 200, headers = {} } = options;
  const result = await context.request.fetch(new URL(`/api/${role}${endpoint}`, origin).href, {
    method, data, headers: { ...headers, ...(token ? { Authorization: token } : {}) },
  });
  const json = await result.json();
  const accepted = Array.isArray(status) ? status : [status];
  assert.ok(accepted.includes(result.status()),
    `${role} ${method} ${endpoint}: HTTP ${result.status()} · ${json.error?.message ?? "unexpected status"}`);
  assert.equal(json.success, result.status() < 400);
  return { value: json.response, token: result.headers().authorization };
}

async function enroll(context, role, name) {
  let phoneNum;
  for (let attempt = 0; attempt < 40; attempt++) {
    phoneNum = phone();
    if ((await request(context, role, "/auth/useful-phone", { method: "POST", status: [200, 409], data: { phoneNum } })).value) break;
    phoneNum = null;
  }
  assert.ok(phoneNum, "No unused phone number remained in the test range.");
  await request(context, role, "/auth/join", {
    method: "POST", data: { name, phoneNum, birthDate: "2012-02-29", profileId: 1, accountInfo },
  });
  return { name, phoneNum };
}

async function signInApi(context, role, { phoneNum }) {
  return request(context, role, "/auth/login", { method: "POST", data: { phoneNum, accountInfo } });
}

async function signIn(page, role, { phoneNum }) {
  await page.goto(new URL(`/${role}/login`, origin).href);
  await page.getByLabel("전화번호", { exact: true }).fill(phoneNum);
  await page.getByLabel("비밀번호", { exact: true }).fill(accountInfo);
  await page.getByRole("button", { name: "로그인", exact: true }).click();
  await page.waitForURL(new URL(`/${role}/`, origin).href);
}

function go(page, role, route) {
  return page.goto(new URL(`/${role}${route}`, origin).href);
}

function button(page, name) {
  return page.getByRole("button", { name, exact: true });
}

async function evidence(page, name) {
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > innerWidth + 1), false, `${name}: horizontal overflow`);
  if (artifacts) {
    fs.mkdirSync(artifacts, { recursive: true });
    await page.screenshot({ path: path.join(artifacts, `${name}-${page.viewportSize().width}.png`), fullPage: true, animations: "disabled" });
  }
}

async function openRequestFromInbox(page, message, destination) {
  const incoming = page.getByRole("region", { name: /처리할 요청/ }).getByRole("link", { name: message });
  await incoming.waitFor({ timeout: 25_000 });
  assert.ok((await incoming.getAttribute("href")).includes(destination));
  await Promise.all([
    page.waitForResponse((res) => res.request().method() === "PATCH" && res.url().endsWith("/read")),
    incoming.click(),
  ]);
  await page.waitForURL((url) => url.pathname === "/parent" + destination && url.searchParams.has("childId"));
}

async function openGuardianCalendar(page, link, date, kind) {
  await link.waitFor();
  assert.equal(await link.evaluate((node) => getComputedStyle(node).textDecorationLine), "none");
  assert.ok((await link.boundingBox()).height >= 44);
  await link.press("Enter");
  await page.waitForURL((url) => url.pathname === "/parent/activity/calendar"
    && url.searchParams.get("date") === date && url.searchParams.get("kind") === kind && url.searchParams.has("childId"));
  await page.getByRole("heading", { name: /의 돈 캘린더/ }).waitFor();
  await page.goBack();
}

async function guardianPaymentHistory(page, childName) {
  await go(page, "parent", "/allowance");
  await page.getByRole("link", { name: "용돈 지급 기록", exact: true }).click();
  await page.getByRole("heading", { name: childName + "의 용돈 지급 기록", exact: true }).waitFor();
  const rows = page.getByRole("list", { name: "용돈 지급 목록" });
  await rows.getByText("3,300원", { exact: true }).waitFor();
  assert.match(await rows.locator("time").first().textContent(), /년 .*월 .*일/);
  await button(page, "정기 용돈").click();
  await rows.getByText("약정 기록", { exact: true }).first().waitFor();
  await rows.getByRole("link", { name: "지급 회차", exact: true }).first().click();
  await page.getByRole("list", { name: "지급 회차 목록" }).waitFor();
  await page.route("**/api/parent/allowance/history?*", (route) => route.fulfill({ status: 503, json: { success: false } }), { times: 1 });
  await go(page, "parent", "/allowance/history");
  await page.getByRole("alert").filter({ hasText: "용돈 지급 기록을 불러오지 못했어요." }).waitFor();
  await button(page, "다시 조회").click();
  await button(page, "일시 용돈").click();
  await rows.getByText("3,300원", { exact: true }).waitFor();
  await evidence(page, "guardian-allowance-records");
}

async function archivedProposal(childPage, parentPage, childId, parentId) {
  const proposalId = Number(sql(`
    INSERT INTO isol_invest.invest_proposal
      (child_sn, parent_sn, create_date, message, quantity, status, ticker, trading_code)
    VALUES (${childId}, ${parentId}, NOW(), '이전 제안 검증 메시지', 3, 5, '005930', 1);
    SET @proposal = LAST_INSERT_ID();
    INSERT INTO isol_invest.invest_proposal_response (create_date, message, proposal_id)
    VALUES (NOW(), '이전 제안 검증 응답', @proposal);
    SELECT @proposal;
  `));
  assert.ok(Number.isSafeInteger(proposalId) && proposalId > 0);
  for (const [page, role] of [[childPage, "child"], [parentPage, "parent"]]) {
    await go(page, role, "/invest/history");
    const entries = page.getByRole("list", { name: "이전 투자 제안" });
    await button(page.getByRole("group", { name: "기록 상태 필터" }), "거절").click();
    const entry = entries.getByRole("link", { name: /이전 제안 검증 메시지/ });
    await entry.waitFor();
    await evidence(page, role + "-archived-proposal-list");
    await entry.press("Enter");
    await page.waitForURL(`**/invest/history/${proposalId}`);
    await page.getByText("이전 제안 검증 메시지", { exact: true }).waitFor();
    await page.getByText("이전 제안 검증 응답", { exact: true }).waitFor();
    await page.reload();
    await page.getByText("이전 제안 검증 메시지", { exact: true }).waitFor();
    await evidence(page, role + "-archived-proposal");
  }
}

async function balance(context, role, token) {
  return (await request(context, role, role === "child" ? "/account/1" : "/account/3", { token })).value;
}

async function transfer(browserPage, childToParent, receiver, value) {
  const role = childToParent ? "child" : "parent";
  const picker = () => Promise.all([
    browserPage.waitForResponse((response) => new URL(response.url()).pathname.endsWith("/v2/family-transfer-recipients")),
    go(browserPage, role, "/account/select"),
  ]).then(([response]) => response);
  const listed = await picker();
  assert.equal(listed.status(), 200);
  assert.equal(new URL(listed.url()).searchParams.get("sendStatus"), childToParent ? "1" : "3");
  const { response: recipients } = await listed.json();
  assert.equal(recipients.length, 1);
  const [recipient] = recipients;
  assert.equal(recipient.recipientId, String(receiver.id));
  assert.equal(recipient.receiverName, receiver.name);
  assert.match(recipient.maskedAccountNum, /^\d{1,3}-(?:[•*]+-?)+\d{2}$/u);
  assert.ok(!JSON.stringify(recipients).includes(receiver.number));

  const family = browserPage.getByRole("region", { name: "연결된 가족", exact: true });
  const card = family.getByRole("button", { name: `${receiver.name} ${recipient.maskedAccountNum}`, exact: true });
  await card.waitFor();
  await evidence(browserPage, role + "-transfer-family-picker");
  const manual = browserPage.getByLabel("받는 계좌번호", { exact: true });
  assert.equal(await manual.isVisible(), false);
  await button(browserPage, "계좌번호로 보내기").click();
  await manual.fill(receiver.number);
  await button(browserPage, childToParent ? "받는 계좌 확인" : "다음").click();
  await browserPage.getByLabel("보낼 금액 (원)", { exact: true }).waitFor();
  await picker();
  await card.click();

  const field = browserPage.getByLabel("보낼 금액 (원)", { exact: true });
  await field.pressSequentially(String(value));
  assert.equal(await field.inputValue(), value.toLocaleString("en-US"));
  await button(browserPage, childToParent ? "송금 검토" : "다음").click();
  await evidence(browserPage, role + "-transfer-review");
  const [submitted] = await Promise.all([
    browserPage.waitForResponse((res) => new URL(res.url()).pathname.endsWith("/v2/transfers")
      && res.request().method() === "POST"),
    button(browserPage, "보내기").click(),
  ]);
  const receipt = (await submitted.json()).response;
  assert.equal(submitted.status(), 201);
  assert.equal(receipt.amountWon, value);
  const body = submitted.request().postDataJSON();
  assert.deepEqual(body, { familyRecipientId: String(receiver.id), sendStatus: childToParent ? 1 : 3, amountWon: value });
  await browserPage.getByText(amount(value), { exact: true }).waitFor();
  await browserPage.reload();
  await browserPage.getByText(amount(value), { exact: true }).waitFor();
  await evidence(browserPage, role + "-transfer-receipt");
  return { receipt, key: submitted.request().headers()["idempotency-key"], body };
}

async function createAllowance(page, parentId, value, message) {
  await go(page, "child", "/allowance/irregular/create");
  const radio = page.locator(`input[type="radio"][value="${parentId}"]`);
  await radio.focus();
  await radio.press("Space");
  assert.equal(await radio.isChecked(), true);
  const amountField = page.getByLabel("요청 금액 (원)", { exact: true });
  await amountField.pressSequentially(String(value));
  assert.equal(await amountField.inputValue(), value.toLocaleString("en-US"));
  await evidence(page, "child-allowance-create");
  await page.getByLabel("용돈이 필요한 이유", { exact: true }).fill(message);
  await button(page, "요청 검토").click();
  await evidence(page, "child-allowance-review");
  const [submitted] = await Promise.all([
    page.waitForResponse((res) => new URL(res.url()).pathname.endsWith("/v2/allowance/requests")
      && res.request().method() === "POST"),
    button(page, "용돈 요청 보내기").click(),
  ]);
  assert.equal(submitted.status(), 201);
  const body = (await submitted.json()).response;
  await page.waitForURL(`**/allowance/irregular/${body.id}`);
  await evidence(page, "child-allowance-request");
  return body.id;
}

async function refuseAllowance(page, id) {
  await go(page, "parent", `/allowance/requests/${id}`);
  await button(page, "거절").click();
  await button(page.getByRole("dialog", { name: "용돈 요청 거절" }), "거절 확정").click();
  await page.getByRole("status").filter({ hasText: /^거절$/ }).waitFor();
  await evidence(page, "parent-allowance-request");
}

async function regularAllowance(parentPage, childPage, parentContext, parentToken, childId) {
  await go(parentPage, "parent", "/allowance/registration");
  await parentPage.getByLabel("매달 보낼 금액 (원)", { exact: true }).fill("4300");
  await parentPage.getByLabel("지급 기간 (개월)", { exact: true }).fill("2");
  await button(parentPage, "다음").click();
  await evidence(parentPage, "parent-regular-review");
  await button(parentPage, "정기 용돈 등록").click();
  await parentPage.waitForURL("**/parent/allowance");
  const { value: plans } = await request(parentContext, "parent", `/v2/allowance-plans?childId=${childId}`, { token: parentToken });
  const plan = plans.find((item) => item.status === "ACTIVE");
  assert.ok(plan, "The plan must be active.");
  assert.equal(plan.amountWon, 4300);
  await go(childPage, "child", "/allowance/irregular");
  await childPage.getByRole("link", { name: "회차별 지급 확인", exact: true }).click();
  const card = childPage.getByRole("list", { name: "정기 용돈 약정 목록" }).getByRole("link", { name: /4,300원.*지급 일정 보기/ });
  await card.waitFor();
  assert.equal(await card.evaluate((element) => getComputedStyle(element).textDecorationLine), "none");
  await evidence(childPage, "child-regular-plans");
  await card.press("Enter");
  await childPage.waitForURL(`**/allowance/regular/${plan.planId}`);
  await childPage.getByRole("heading", { name: "정기 용돈 회차", exact: true }).waitFor();
  const nextAllowance = childPage.getByRole("region", { name: "다음에 받을 용돈" });
  await nextAllowance.getByText("4,300원", { exact: true }).waitFor();
  const dueDate = await nextAllowance.locator("time").getAttribute("datetime");
  assert.match(await nextAllowance.locator("time").textContent(), /년 .*월 .*일/);
  const upcoming = childPage.getByRole("list", { name: "지급 회차", exact: true });
  await upcoming.getByText("받을 예정", { exact: true }).first().waitFor();
  await evidence(childPage, "child-regular-occurrences");
  await upcoming.getByRole("link", { name: /달력 보기/ }).first().click();
  await childPage.waitForURL((url) => url.pathname.endsWith("/activity/calendar")
    && url.searchParams.get("date") === dueDate && url.searchParams.get("kind") === "allowance");
  await childPage.getByRole("heading", { name: "돈 캘린더", exact: true }).waitFor();
  await childPage.goBack();
  await nextAllowance.getByText("4,300원", { exact: true }).waitFor();
  await childPage.getByRole("link", { name: "입출금 내역", exact: true }).click();
  await childPage.waitForURL("**/child/account/history");
  await childPage.getByRole("heading", { name: "계좌 입출금 내역", exact: true }).waitFor();
  await childPage.goBack();
  await nextAllowance.getByText("4,300원", { exact: true }).waitFor();
  await childPage.getByRole("link", { name: "정기 용돈 목록", exact: true }).click();
  await card.waitFor();
  await go(parentPage, "parent", `/allowance/plans/${plan.planId}/occurrences`);
  const guardianSchedule = parentPage.getByRole("list", { name: "지급 회차 목록" });
  const guardianNext = parentPage.getByRole("region", { name: "다음에 줄 용돈", exact: true });
  await guardianNext.getByText("4,300원", { exact: true }).waitFor();
  const guardianDue = await guardianNext.locator("time").getAttribute("datetime");
  await openGuardianCalendar(parentPage, guardianSchedule.getByRole("link", { name: /달력 보기$/ }).first(), guardianDue, "allowance");
  await guardianNext.getByText("4,300원", { exact: true }).waitFor();
  await evidence(parentPage, "parent-regular-occurrences");
  return plan.planId;
}

async function createLoan(childPage, child, childToken, title) {
  await go(childPage, "child", "/loan/who");
  await childPage.getByRole("button", { name: "검증보호자", exact: false }).click();
  await button(childPage, "다음").click();
  await childPage.waitForURL("**/loan/money");
  await button(childPage, "1").click();
  await button(childPage, "2").click();
  await button(childPage, "00").click();
  await button(childPage, "0").click();
  await button(childPage, "다음").click();
  await childPage.waitForURL("**/loan/period");
  await button(childPage, "2개월").click();
  await button(childPage, "다음").click();
  await childPage.getByLabel("대출 신청 제목", { exact: true }).fill(title);
  await childPage.getByLabel("보호자에게 보낼 메시지", { exact: true }).fill("대출 절차를 연습해요");
  await button(childPage, "다음").click();
  await evidence(childPage, "child-loan-review");
  await button(childPage, "대출 신청 보내기").click();
  await childPage.waitForURL("**/loan/complete");
  const { value: loans } = await request(child, "child", "/loan", { token: childToken });
  const loan = loans.find((item) => item.title === title);
  assert.equal(loan.amount, 12000);
  assert.equal(loan.status, 1);
  return loan;
}

async function loanFlow(childPage, parentPage, child, parent, childToken, parentToken) {
  const startingChildBalance = (await balance(child, "child", childToken)).balance;
  const startingParentBalance = (await balance(parent, "parent", parentToken)).balance;
  await go(parentPage, "parent", "/notification");
  const declined = await createLoan(childPage, child, childToken, "검증 대출 거절");
  await openRequestFromInbox(parentPage, /검증아이님이 대출을 신청했어요/, `/loan/detail/${declined.id}`);
  await button(parentPage, "거절").click();
  await parentPage.getByRole("group", { name: "대출 신청 처리 확인" }).getByRole("button", { name: "확인", exact: true }).click();
  await parentPage.getByText("거절", { exact: true }).waitFor();
  const declinedDetail = await request(child, "child", `/loan/detail/${declined.id}`, { token: childToken });
  assert.equal(declinedDetail.value.status, 5);
  assert.equal((await balance(child, "child", childToken)).balance, startingChildBalance);
  assert.equal((await balance(parent, "parent", parentToken)).balance, startingParentBalance);

  for (const [page, role] of [[childPage, "child"], [parentPage, "parent"]]) {
    await go(page, role, "/loan/history");
    const filters = page.getByRole("group", { name: "기록 상태 필터" });
    await button(filters, "완료").click();
    await page.getByText("선택한 달에 해당하는 대출 기록이 없어요.").waitFor();
    const illustration = page.locator('[role="status"] img');
    assert.ok((await illustration.boundingBox()).width <= 72);
    await evidence(page, role + "-loan-history-empty");
    await button(filters, "거절").click();
    const refused = page.getByRole("link", { name: /검증 대출 거절/ });
    await refused.waitFor();
    await evidence(page, role + "-loan-history-record");
    const monthButton = page.getByRole("button", { name: /조회 월 선택/ });
    await monthButton.click();
    const monthDialog = page.getByRole("dialog", { name: "조회할 달 선택" });
    await evidence(page, role + "-loan-history-month");
    await button(monthDialog, "이전 해").click();
    await button(monthDialog, "01월").click();
    await refused.waitFor({ state: "hidden" });
    await button(page, "다음 달").click();
    assert.match(await monthButton.textContent(), /2월/);
    await button(page, "이전 달").click();
    assert.match(await monthButton.textContent(), /1월/);
    await monthButton.click();
    await button(monthDialog, "다음 해").click();
    const month = new Intl.DateTimeFormat("ko-KR", { timeZone: "Asia/Seoul", month: "2-digit" })
      .formatToParts().find((part) => part.type === "month").value;
    await button(monthDialog, `${month}월`).click();
    await refused.press("Enter");
    await page.waitForURL(`**/loan/${role === "child" ? "detail" : "detailOnGoing"}/${declined.id}`);
  }

  const loan = await createLoan(childPage, child, childToken, "검증 대출");
  await go(parentPage, "parent", `/loan/detail/${loan.id}`);
  await parentPage.getByRole("heading", { name: "검증 대출", exact: true }).waitFor();
  await evidence(parentPage, "parent-loan-decision");
  await button(parentPage, "신청 승인").click();
  await parentPage.getByRole("group", { name: "대출 신청 처리 확인" }).getByRole("button", { name: "확인", exact: true }).click();
  await button(parentPage, "대출금 지급").click();
  await button(parentPage, "지급 확인").click();
  await parentPage.getByText("지급 완료", { exact: true }).waitFor();
  assert.equal((await balance(child, "child", childToken)).balance, startingChildBalance + 12000);
  assert.equal((await balance(parent, "parent", parentToken)).balance, startingParentBalance - 12000);
  const guardianInstallments = parentPage.getByRole("list", { name: "상환 회차" });
  const firstDue = await guardianInstallments.locator("time").first().getAttribute("datetime");
  await openGuardianCalendar(parentPage, guardianInstallments.getByRole("link", { name: /달력 보기$/ }).first(), firstDue, "loan");
  await guardianInstallments.getByText("납부 예정", { exact: true }).first().waitFor();
  await evidence(parentPage, "parent-loan-funded");

  await go(childPage, "child", `/loan/detail/${loan.id}`);
  const schedule = childPage.getByRole("region", { name: "상환 일정", exact: true });
  await schedule.getByRole("link", { name: /달력 보기$/ }).first().click();
  await childPage.waitForURL((url) => url.pathname === "/child/activity/calendar"
    && url.searchParams.get("date") === firstDue && url.searchParams.get("kind") === "repayment");
  await childPage.goBack();
  await button(childPage, "남은 금액 전부 입력").click();
  const amountField = childPage.getByLabel("납부할 금액 (원)", { exact: true });
  const paid = Number((await amountField.inputValue()).replaceAll(",", ""));
  assert.ok(paid >= 6000);
  assert.equal(await amountField.inputValue(), paid.toLocaleString("en-US"));
  await button(childPage, "상환 검토").click();
  await evidence(childPage, "child-loan-repayment-review");
  await button(childPage, "상환 확정").click();
  await childPage.waitForURL("**/repayments/*");
  await childPage.getByText("납부한 금액", { exact: true }).waitFor();
  await childPage.reload();
  await childPage.getByText("납부한 금액", { exact: true }).waitFor();
  await evidence(childPage, "child-loan-repayment-receipt");
  await childPage.getByRole("link", { name: "상환 일정 확인", exact: true }).click();
  await schedule.waitFor();
  assert.equal((await balance(child, "child", childToken)).balance, startingChildBalance + 12000 - paid);
  assert.equal((await balance(parent, "parent", parentToken)).balance, startingParentBalance - 12000 + paid);
  const { value: summary } = await request(parent, "parent", `/v2/loans/${loan.id}`, { token: parentToken });
  assert.equal(summary.installments.length, 2);
  assert.equal(summary.repayments.length, 1);
  return loan.id;
}

async function main() {
  const browserType = process.env.ISOL_E2E_BROWSER === "webkit" ? webkit : chromium;
  const childWidth = Number(process.env.ISOL_E2E_CHILD_WIDTH ?? "320");
  const parentWidth = Number(process.env.ISOL_E2E_PARENT_WIDTH ?? "1440");
  const browser = await browserType.launch();
  const child = await browser.newContext({ viewport: { width: childWidth, height: 850 } });
  const parent = await browser.newContext({ viewport: { width: parentWidth, height: 850 } });
  const childPage = await child.newPage();
  const parentPage = await parent.newPage();
  const pageErrors = [];
  for (const page of [childPage, parentPage]) {
    page.setDefaultTimeout(10000);
    page.on("pageerror", (error) => pageErrors.push(error.message));
  }
  try {
    const childFixture = await enroll(child, "child", "검증아이");
    const parentFixture = await enroll(parent, "parent", "검증부모");
    const login = await signInApi(child, "child", childFixture);
    const linked = await request(child, "child", "/users", {
      method: "POST", token: login.token, data: { phoneNum: parentFixture.phoneNum, parentsAlias: "검증보호자" },
    });
    const guardian = await signInApi(parent, "parent", parentFixture);
    const childId = linked.value.sn;
    const parentId = guardian.value.sn;
    assert.ok(Number.isSafeInteger(childId) && Number.isSafeInteger(parentId));
    assert.deepEqual(linked.value.familyInfo.map(({ sn }) => sn), [parentId]);
    assert.deepEqual(guardian.value.familyInfo.map(({ sn }) => sn), [childId]);
    const childToken = linked.token ?? login.token;
    const parentToken = guardian.token;
    assert.equal(sql(`UPDATE isol_external.account SET balance=50000 WHERE user_sn=${childId} AND status=1; SELECT ROW_COUNT();`), "1");
    assert.equal(sql(`UPDATE isol_external.account SET balance=100000 WHERE user_sn=${parentId} AND status=3; SELECT ROW_COUNT();`), "1");
    const childAccount = await balance(child, "child", childToken);
    const parentAccount = await balance(parent, "parent", parentToken);
    await request(parent, "parent", "/users/child-manage", {
      method: "PUT", token: parentToken, data: { childSn: childId, baseRate: 3.5, loanLimit: 5, investLimit: 10 },
    });
    await Promise.all([signIn(childPage, "child", childFixture), signIn(parentPage, "parent", parentFixture)]);
    await parentPage.getByRole("button", { name: childFixture.name }).first().click();
    await Promise.all([evidence(childPage, "child-home"), evidence(parentPage, "parent-home")]);
    console.log("PASS linked child and guardian with disposable DB accounts");
    await archivedProposal(childPage, parentPage, childId, parentId);
    console.log("PASS both roles restored the same archived proposal and guardian reply after reload");
    if (process.env.ISOL_E2E_ARCHIVE_ONLY === "1") return;

    const transferResult = await transfer(childPage, true, { id: parentId, name: "검증보호자", number: parentAccount.accountNum }, 2000);
    const replay = await request(child, "child", "/v2/transfers", {
      method: "POST", token: childToken, headers: { "Idempotency-Key": transferResult.key }, data: transferResult.body, status: 201,
    });
    assert.equal(transferResult.receipt.id, replay.value.id);
    await request(parent, "parent", `/v2/transfers/${replay.value.id}`, { token: parentToken, status: 404 });
    assert.equal((await balance(child, "child", childToken)).balance, 48000);
    assert.equal((await balance(parent, "parent", parentToken)).balance, 102000);
    await transfer(parentPage, false, { id: childId, name: childFixture.name, number: childAccount.accountNum }, 1300);
    assert.equal((await balance(child, "child", childToken)).balance, 49300);
    assert.equal((await balance(parent, "parent", parentToken)).balance, 100700);
    for (const [page, role, outgoing, incoming] of [[childPage, "child", 2000, 1300], [parentPage, "parent", 1300, 2000]]) {
      await go(page, role, "/");
      await page.getByRole("link", { name: "계좌 입출금 내역", exact: true }).click();
      await page.getByRole("heading", { name: "계좌 입출금 내역", exact: true }).waitFor();
      await page.getByText("−" + amount(outgoing), { exact: true }).waitFor();
      await page.getByText("+" + amount(incoming), { exact: true }).waitFor();
      await evidence(page, role + "-account-history");
    }
    console.log("PASS both family transfer pickers and manual lookups, masked recipients, receipts, history, balances and idempotency");
    if (process.env.ISOL_E2E_TRANSFERS_ONLY === "1") return;

    const acceptedId = await createAllowance(childPage, parentId, 3300, "검증 용돈 지급");
    await go(parentPage, "parent", "/notification");
    await openRequestFromInbox(parentPage, /검증아이님이 용돈을 요청했어요/, `/allowance/requests/${acceptedId}`);
    const noticeAfterRead = (await request(parent, "parent", "/notifications", { token: parentToken })).value
      .find(({ targetType, targetId }) => targetType === "ALLOWANCE_REQUEST" && targetId === String(acceptedId));
    assert.ok(noticeAfterRead.readAt && noticeAfterRead.actionRequired);
    await go(parentPage, "parent", "/allowance");
    const requestCard = parentPage.getByRole("article").filter({ hasText: "검증 용돈 지급" });
    const review = parentPage.getByRole("dialog", { name: "용돈 지급 확인" });
    await button(requestCard, "지급하기").waitFor();
    await evidence(parentPage, "parent-allowance-overview");
    await button(requestCard, "지급하기").press("Enter");
    await review.getByText("100,700원", { exact: true }).waitFor();
    await parentPage.keyboard.press("Escape");
    await review.waitFor({ state: "hidden" });
    await button(requestCard, "지급하기").click();
    await evidence(parentPage, "parent-allowance-payment-review");

    const updateFunds = (value) => sql(`UPDATE isol_external.account SET balance=${value} WHERE user_sn=${parentId} AND status=3; SELECT ROW_COUNT();`);
    const receipts = () => sql(`SELECT COUNT(*) FROM isol_external.isol_account_transfer WHERE actor_id=${parentId} AND operation='PAYOUT' AND request_key=SHA2('allowance:temporal:${acceptedId}', 256);`);
    assert.equal(updateFunds(1000), "1");
    const [conflict] = await Promise.all([
      parentPage.waitForResponse((response) => new URL(response.url()).pathname.endsWith(`/v2/allowance/requests/${acceptedId}/decisions`)),
      button(review, "지급 확정").click(),
    ]);
    assert.equal(conflict.status(), 409);
    await review.waitFor({ state: "hidden" });
    await requestCard.getByRole("status").filter({ hasText: "지급 실패" }).waitFor();
    await requestCard.getByRole("alert").filter({ hasText: "보호자 지급 계좌의 잔액이 부족해요." }).waitFor();
    assert.equal((await balance(child, "child", childToken)).balance, 49300);
    assert.equal(receipts(), "0");
    await parentPage.reload();
    await requestCard.getByRole("alert").filter({ hasText: "보호자 지급 계좌의 잔액이 부족해요." }).waitFor();
    assert.equal(await button(requestCard, "지급 다시 시도").isDisabled(), true);
    await evidence(parentPage, "parent-allowance-insufficient-funds");
    assert.equal(updateFunds(100700), "1");
    await button(requestCard, "새로고침").click();
    await button(requestCard, "지급 다시 시도").click();
    await button(review, "지급 확정").click();
    await requestCard.getByRole("status").filter({ hasText: "지급 완료" }).waitFor();
    assert.equal(receipts(), "1");
    await go(childPage, "child", `/allowance/irregular/${acceptedId}`);
    await childPage.getByText("지급 완료", { exact: true }).waitFor();
    assert.equal((await balance(child, "child", childToken)).balance, 52600);
    assert.equal((await balance(parent, "parent", parentToken)).balance, 97400);
    const noticeAfterPayment = (await request(parent, "parent", "/notifications", { token: parentToken })).value
      .find(({ notificationSerialNumber }) => notificationSerialNumber === noticeAfterRead.notificationSerialNumber);
    assert.equal(noticeAfterPayment.actionRequired, false);
    const declinedId = await createAllowance(childPage, parentId, 3500, "검증 용돈 거절");
    await refuseAllowance(parentPage, declinedId);
    const cancelledId = await createAllowance(childPage, parentId, 3700, "검증 용돈 취소");
    await button(childPage, "요청 취소").click();
    await button(childPage, "취소 확정").click();
    await childPage.getByText("취소", { exact: true }).waitFor();
    const cancelled = await request(child, "child", `/v2/allowance/requests/${cancelledId}`, { token: childToken });
    assert.equal(cancelled.value.status, 6);
    assert.equal((await balance(child, "child", childToken)).balance, 52600);
    console.log("PASS allowance, real insufficient-funds conflict, same-request retry and single ledger receipt, refusal and cancellation");

    const planId = await regularAllowance(parentPage, childPage, parent, parentToken, childId);
    await go(parentPage, "parent", `/allowance/update/${planId}`);
    const scheduledAmount = parentPage.getByLabel("매달 보낼 금액 (원)", { exact: true });
    await scheduledAmount.fill("4700");
    assert.equal(await scheduledAmount.inputValue(), "4,700");
    await button(parentPage, "다음").click();
    await button(parentPage, "정기 용돈 변경").click();
    await parentPage.waitForURL("**/parent/allowance");
    const { value: nextPlans } = await request(parent, "parent", `/v2/allowance-plans?childId=${childId}`, { token: parentToken });
    assert.equal(nextPlans.find((item) => item.status === "ACTIVE").amountWon, 4700);
    await button(parentPage, "해지하기").click();
    await button(parentPage, "해지 확인").click();
    await parentPage.getByText("등록된 정기 용돈이 없어요.", { exact: true }).waitFor();
    await go(childPage, "child", `/allowance/regular/${planId}`);
    await childPage.getByText("예정된 지급이 없어요.", { exact: true }).waitFor();
    await childPage.getByRole("list", { name: "처리된 지급 회차" }).getByText("취소", { exact: true }).first().waitFor();
    await evidence(childPage, "child-regular-cancelled");
    console.log("PASS regular allowance registration, both schedule views, change and cancellation");

    const loanId = await loanFlow(childPage, parentPage, child, parent, childToken, parentToken);
    assert.ok(loanId > 0);
    console.log("PASS loan request, approval, funding, repayment, persisted receipt and both roles' final balances");

    await go(childPage, "child", "/");
    const rules = childPage.locator(".child-account-rules");
    await rules.locator("summary").click();
    await rules.locator("dd").first().waitFor();
    await evidence(childPage, "child-account-rules");
    await request(parent, "parent", "/users/child-manage", {
      method: "PUT", token: parentToken, data: { childSn: childId, baseRate: 0, loanLimit: 0, investLimit: 0 },
    });
    await childPage.reload();
    await rules.locator("summary").click();
    await rules.getByText("연 0%", { exact: true }).waitFor();
    assert.equal(await rules.getByText("0원", { exact: true }).count(), 2);
    await evidence(childPage, "child-account-rules-zero");
    console.log("PASS child account terms, including explicit zero values");

    await guardianPaymentHistory(parentPage, childFixture.name);

    for (const [page, role, routes] of [[childPage, "child", [
      ["/allowance/irregular", "용돈 조르기"],
      ["/allowance/irregular/history", "용돈 요청 내역"],
      ["/allowance/regular", "정기 용돈 약정"],
      ["/allowance/history", "계좌 입출금 내역"],
      ["/loan/main", "빌리기"],
      ["/loan/history", "빌린 기록"],
      ["/loan/credit", "신뢰도 산출 방법"],
    ]], [parentPage, "parent", [
      ["/allowance", childFixture.name + "의 용돈 관리"],
      ["/allowance/history", childFixture.name + "의 용돈 지급 기록"],
      ["/loan/main", childFixture.name + "의 대출 관리"],
      ["/loan/history", "빌려준 기록"],
      ["/loan/credit", "신뢰도 산출 방법"],
    ]]]) {
      for (const [route, title] of routes) {
        await go(page, role, route);
        await page.getByRole("heading", { name: title, exact: true }).waitFor();
        await evidence(page, role + "-" + route.slice(1).replaceAll("/", "-"));
      }
    }
    console.log("PASS account, allowance and loan route review at both selected widths");
    assert.deepEqual(pageErrors, []);
  } catch (error) {
    if (artifacts) {
      await Promise.allSettled([evidence(childPage, "child-error"), evidence(parentPage, "parent-error")]);
      console.error("Last pages", childPage.url(), parentPage.url(), pageErrors);
    }
    throw error;
  } finally {
    await browser.close();
  }
}

main().catch((error) => { console.error(error); process.exitCode = 1; });
