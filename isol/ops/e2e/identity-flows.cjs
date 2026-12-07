const assert = require("node:assert/strict");
const { randomInt } = require("node:crypto");
const { mkdirSync } = require("node:fs");
const { join } = require("node:path");
const { chromium, webkit } = require("playwright");

const base = new URL(process.env.ISOL_E2E_BASE_URL || "http://127.0.0.1:41810");
assert.equal(process.env.ISOL_E2E_ISOLATED, "1", "Use a disposable E2E database");
assert.equal(base.hostname, "127.0.0.1", "The identity suite only writes to a local test stack");

const fixedPassword = "248610";
const exact = { exact: true };
const e2eArtifacts = process.env.ISOL_E2E_ARTIFACTS_DIR;
if (e2eArtifacts) mkdirSync(e2eArtifacts, { recursive: true });
const widths = (process.env.ISOL_E2E_IDENTITY_WIDTHS || "320,1440").split(",").map(Number);
const engine = process.env.ISOL_E2E_IDENTITY_BROWSER === "webkit" ? webkit : chromium;

const button = (page, name) => page.getByRole("button", { name, exact: true });
const link = (page, name) => page.getByRole("link", { name, exact: true });
const text = (page, content) => page.getByText(content, exact);
const address = (role, path) => new URL("/" + role + path, base).href;

async function newFixturePhone(role) {
  for (let attempt = 0; attempt < 30; attempt++) {
    const phoneNum = "010-0000-" + randomInt(2000, 4999);
    const response = await fetch(new URL("/api/" + role + "/auth/useful-phone", base), {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ phoneNum }),
    });
    if (response.ok && (await response.json()).response === true) return phoneNum;
  }
  throw new Error("Couldn't find a fresh test phone for " + role);
}

async function checkViewport(page, width, name) {
  const size = await page.evaluate(() => [document.documentElement.clientWidth, document.documentElement.scrollWidth]);
  assert.deepEqual(size, [width, width], name + " fits the viewport");
  if (e2eArtifacts) await page.screenshot({ path: join(e2eArtifacts, name + "-" + width + ".png"), fullPage: true });
}

async function enterNameAndPhone(page, person) {
  await page.getByLabel("이름", exact).fill(person.name);
  await button(page, "다음").click();
  await page.getByLabel("휴대전화 번호", exact).fill(person.phone.replaceAll("-", ""));
  await button(page, "다음").click();
}

async function signup(page, role, person, width) {
  await page.goto(address(role, "/signup"));
  await enterNameAndPhone(page, person);
  await page.getByLabel("6자리 숫자 비밀번호", exact).fill(fixedPassword);
  await page.getByLabel("비밀번호 확인", exact).fill("000000");
  await button(page, "다음").click();
  assert.match(await page.getByRole("alert").innerText(), /비밀번호/);
  await page.getByLabel("비밀번호 확인", exact).fill(fixedPassword);
  await button(page, "다음").click();
  const birthday = page.getByRole("textbox", { name: "생년월일" });
  await birthday.fill("20010229");
  await button(page, "다음").click();
  assert.match(await page.getByRole("alert").innerText(), /YYYY-MM-DD/);
  await button(page, "달력 열기").click();
  await page.getByRole("combobox", { name: "연도" }).selectOption("2000");
  await page.getByRole("combobox", { name: "월", exact: true }).selectOption("2");
  await checkViewport(page, width, role + "-identity-birthday");
  await page.locator('[data-date="2000-02-29"]').click();
  assert.equal(await birthday.inputValue(), "2000-02-29");
  await button(page, "다음").click();
  await page.getByRole("group", { name: "프로필 그림" }).getByRole("button").first().click();
  const joined = page.waitForResponse((res) => res.url().endsWith("/auth/join") && res.request().method() === "POST");
  await button(page, "가입하기").click();
  assert.equal((await joined).status(), 200);
  await text(page, "가입을 완료했어요").waitFor();
  await page.goto(address(role, "/signup"));
  await enterNameAndPhone(page, person);
  await page.getByRole("alert").waitFor();
}

async function login(page, role, person) {
  await page.goto(address(role, "/mypage"));
  await page.waitForURL(address(role, "/login"));
  await page.getByLabel("전화번호", exact).fill(person.phone);
  await page.getByLabel("비밀번호", exact).fill("000000");
  await button(page, "로그인").click();
  assert.match(await page.getByRole("alert").innerText(), /전화번호와 비밀번호/);
  await page.getByLabel("비밀번호", exact).fill(fixedPassword);
  const signedIn = page.waitForResponse((res) => res.url().endsWith("/auth/login") && res.status() === 200);
  await button(page, "로그인").click();
  const identity = (await (await signedIn).json()).response;
  assert.ok(Number.isSafeInteger(identity.sn) && identity.sn > 0 && identity.sn < 1000000000);
  await page.waitForURL(address(role, "/mypage"));
  await text(page, person.name).first().waitFor();
  return identity.sn;
}

async function editProfile(page, role, person, width) {
  await text(page, "2000-02-29").waitFor();
  await button(page, role === "child" ? "수정" : "내 정보 수정").click();
  assert.equal(await page.getByRole("textbox", { name: "생년월일", exact: true }).inputValue(), "2000-02-29");
  await page.getByLabel("이름", exact).fill(person.updatedName);
  const updated = page.waitForResponse((res) => res.url().endsWith("/users") && res.request().method() === "PUT");
  await button(page, "저장").click();
  const receipt = await updated;
  assert.equal(receipt.status(), 200, role + " can save profile without changing phone");
  assert.equal(receipt.request().postDataJSON().birthDate, "2000-02-29", role + " retains leap day when changing only name");
  assert.equal((await receipt.json()).response.phoneNum, person.phone);
  await page.reload();
  await text(page, person.updatedName).first().waitFor();
  await text(page, "2000-02-29").waitFor();
  await checkViewport(page, width, role + "-identity-profile");
}

async function verifyRefresh(context, page, role, person) {
  let refreshes = 0;
  const seeRefresh = (req) => {
    if (req.url().endsWith("/api/" + role + "/auth/token")) refreshes++;
  };
  page.on("request", seeRefresh);
  try {
    await context.addCookies([{ name: "isol-" + role + "-accessToken", value: "expired-test-token", url: base.origin }]);
    await page.reload();
    await text(page, person.updatedName).first().waitFor();
    assert.equal(refreshes, 1, role + " profile and family reads share token refresh");
  } finally {
    page.off("request", seeRefresh);
  }
}

async function connect(child, parentPerson) {
  await button(child, "보호자 추가").click();
  const search = child.getByRole("textbox", { name: "보호자 연락처 검색" });
  await search.fill(parentPerson.phone);
  const candidate = button(child, parentPerson.updatedName + " 전화번호 끝 " + parentPerson.phone.slice(-4));
  await candidate.click();
  assert.equal(await candidate.getAttribute("aria-pressed"), "true");
  await checkViewport(child, child.viewportSize().width, "child-guardian-search");
  await search.fill("");
  assert.equal(await button(child, "다음").isDisabled(), true);
  await search.fill(parentPerson.phone);
  await candidate.click();
  await button(child, "다음").click();
  await child.getByPlaceholder("부모님을 뭐라고 부를까요?").fill("우리엄마");
  const connected = child.waitForResponse((res) => res.url().endsWith("/users") && res.request().method() === "POST");
  await button(child, "추가하기").click();
  assert.equal((await connected).status(), 200);
  await button(child, "완료").click();
  await text(child, "우리엄마").waitFor();
}

async function unlinkFromChild(child) {
  await child.goto(address("child", "/mypage"));
  await button(child, "연결 관리").click();
  await button(child, "우리엄마").click();
  await button(child, "연결 해제").click();
  const dialog = child.getByRole("dialog", { name: "보호자 연결을 해제할까요?" });
  await dialog.waitFor();
  await child.keyboard.press("Escape");
  await dialog.waitFor({ state: "hidden" });
  await button(child, "우리엄마").waitFor();
  await button(child, "연결 해제").click();
  await button(dialog, "연결 해제 확정").click();
  await text(child, "연결된 보호자가 없어요.").waitFor();
}

async function settings(parent, childPerson, childId, width) {
  await parent.reload();
  await link(parent, childPerson.updatedName).click();
  await parent.waitForURL(address("parent", "/mypage/child/" + childId));
  await text(parent, "2000-02-29").waitFor();
  await button(parent, "관리 조건 수정").click();
  await parent.getByRole("textbox", { name: "기준금리", exact: true }).fill("4.5");
  const investLimit = parent.getByRole("textbox", { name: "주문당 투자 상한액 (원)", exact: true });
  const loanLimit = parent.getByRole("textbox", { name: "신청당 대출 상한액 (원)", exact: true });
  await investLimit.fill("150001");
  await loanLimit.fill("120000");
  assert.equal(await investLimit.inputValue(), "150,001");
  assert.equal(await loanLimit.inputValue(), "120,000");
  await button(parent, "관리 조건 저장").click();
  await parent.getByRole("alert").filter({ hasText: "10,000원 단위" }).waitFor();
  await investLimit.fill("150000");
  assert.equal(await investLimit.inputValue(), "150,000");
  await checkViewport(parent, width, "parent-identity-settings");
  const response = parent.waitForResponse((res) => res.url().endsWith("/users/child-manage") && res.request().method() === "PUT");
  await button(parent, "관리 조건 저장").click();
  const receipt = await response;
  assert.equal(receipt.status(), 200, "five-digit child ID accepted after connect without parent relogin");
  const policy = (await receipt.json()).response;
  assert.equal(policy.loanLimit, 12);
  assert.equal(policy.investLimit, 15);
  assert.equal(policy.baseRate, 4.5);
  await text(parent, "관리 조건을 변경했어요.").waitFor();
  await parent.reload();
  await text(parent, "4.5 %").waitFor();
  await text(parent, "150,000원").waitFor();
  await text(parent, "120,000원").waitFor();
}

async function notificationFlow(parent, child, childPerson, parentPerson, width) {
  const message = childPerson.updatedName + "님이 보호자로 연결했어요.";
  const inbox = address("parent", "/notification");
  const listApi = "**/api/parent/notifications";
  await parent.route(listApi, (route) => route.fulfill({ status: 503, json: { success: false } }), { times: 1 });
  await parent.goto(inbox);
  await text(parent, "알림을 불러오지 못했어요.").waitFor();
  await button(parent, "다시 조회").click();
  await text(parent, message).waitFor();
  await checkViewport(parent, width, "parent-identity-notifications");
  await button(parent, "미션").click();
  await text(parent, "이 종류의 알림이 없어요").waitFor();
  await button(parent, "기타").click();
  await text(parent, message).waitFor();
  await parent.getByRole("link", { name: new RegExp(message) }).click();
  await parent.waitForURL(address("parent", "/mypage"));
  await parent.goto(inbox);
  await text(parent, message).waitFor();

  await button(parent, "전체 삭제").click();
  await button(parent, "취소").click();
  await text(parent, message).waitFor();
  await parent.route(listApi + "/*", (route) => route.fulfill({ status: 503, json: { success: false } }), { times: 1 });
  await button(parent, message + " 알림 삭제").click();
  await text(parent, "알림을 삭제하지 못했어요. 다시 시도해 주세요.").waitFor();
  await text(parent, message).waitFor();
  await button(parent, message + " 알림 삭제").click();
  await text(parent, "알림이 없어요").waitFor();
  await parent.reload();
  await text(parent, "알림이 없어요").waitFor();

  await unlinkFromChild(child);
  await connect(child, parentPerson);
  await parent.reload();
  await text(parent, message).waitFor();
  await button(parent, "전체 삭제").click();
  await button(parent, "모두 삭제").click();
  await text(parent, "알림이 없어요").waitFor();
  await parent.reload();
  await text(parent, "알림이 없어요").waitFor();

  await child.goto(address("child", "/notification"));
  await text(child, "알림이 없어요").waitFor();
  await checkViewport(child, width, "child-identity-notifications");
  await link(child, "홈으로").click();
  await child.waitForURL(address("child", "/"));
}

async function run(browser, width) {
  const context = await browser.newContext({ viewport: { width, height: 900 } });
  const child = await context.newPage();
  const parent = await context.newPage();
  for (const page of [child, parent]) {
    page.setDefaultTimeout(12000);
    page.on("dialog", (dialog) => dialog.accept());
  }
  const errors = [];
  child.on("pageerror", (error) => errors.push(error.message));
  parent.on("pageerror", (error) => errors.push(error.message));
  const childPerson = { name: "별이", updatedName: "별하나", phone: await newFixturePhone("child") };
  const parentPerson = { name: "보라", updatedName: "보라별", phone: await newFixturePhone("parent") };
  try {
    await signup(parent, "parent", parentPerson, width);
    await signup(child, "child", childPerson, width);
    await login(parent, "parent", parentPerson);
    const childId = await login(child, "child", childPerson);
    await editProfile(parent, "parent", parentPerson, width);
    await editProfile(child, "child", childPerson, width);
    await verifyRefresh(context, parent, "parent", parentPerson);
    await verifyRefresh(context, child, "child", childPerson);
    await connect(child, parentPerson);
    await settings(parent, childPerson, childId, width);
    await notificationFlow(parent, child, childPerson, parentPerson, width);

    await parent.goto(address("parent", "/mypage/child/" + childId));
    await button(parent, "아이 연결 삭제").click();
    const unlink = parent.getByRole("dialog", { name: /아이와 연결을 해제할까요/ });
    await button(unlink, "돌아가기").click();
    await unlink.waitFor({ state: "hidden" });
    await button(parent, "아이 연결 삭제").click();
    await button(unlink, "연결 해제 확정").click();
    await parent.waitForURL(address("parent", "/mypage"));
    await text(parent, "연결된 자녀가 없어요.").waitFor();
    await child.goto(address("child", "/mypage"));
    await text(child, "연결된 보호자가 없어요.").waitFor();
    await button(parent, "로그아웃").click();
    await parent.waitForURL(address("parent", "/login"));
    await parent.goto(address("parent", "/notification"));
    await parent.waitForURL(address("parent", "/login"));
    await child.reload();
    await text(child, childPerson.updatedName).first().waitFor();
    await button(child, "로그아웃").click();
    await child.waitForURL(address("child", "/login"));
    assert.deepEqual(errors, []);
    console.log("Identity " + engine.name() + " both roles " + width + "px: signup, login, profile save, session refresh, link, settings, inbox, unlink and isolated logout passed");
  } catch (error) {
    if (e2eArtifacts) {
      await child.screenshot({ path: join(e2eArtifacts, "identity-child-error-" + width + ".png"), fullPage: true }).catch(() => {});
      await parent.screenshot({ path: join(e2eArtifacts, "identity-parent-error-" + width + ".png"), fullPage: true }).catch(() => {});
    }
    throw error;
  } finally {
    await context.close();
  }
}

(async () => {
  const browser = await engine.launch();
  try {
    for (const width of widths) await run(browser, width);
  } finally {
    await browser.close();
  }
})().catch((error) => { console.error(error); process.exitCode = 1; });
