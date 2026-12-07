const assert = require("node:assert/strict");
const { mkdirSync } = require("node:fs");
const { join } = require("node:path");
const { chromium, webkit } = require("playwright");

const origins = {
  child: new URL(process.env.ISOL_E2E_CHILD_UI ?? "http://127.0.0.1:43111"),
  parent: new URL(process.env.ISOL_E2E_PARENT_UI ?? "http://127.0.0.1:43112"),
};
const artifacts = process.env.ISOL_E2E_ARTIFACTS;
const maskedAccountNum = "270-••••-••••-03";
const rawAccountNum = "270-6789-1234-03";
const button = (page, name) => page.getByRole("button", { name, exact: true });
const signInHeaders = { authorization: "fixture-access-token", "refresh-token": "fixture-refresh-token" };

assert.equal(process.env.ISOL_E2E_ISOLATED, "1", "Use disposable local frontend previews.");
for (const origin of Object.values(origins)) {
  assert.equal(origin.protocol, "http:");
  assert.equal(origin.hostname, "127.0.0.1");
  assert.ok(origin.port && origin.port !== "41800");
}

async function checkFit(page, name) {
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, name);
  if (artifacts) {
    mkdirSync(artifacts, { recursive: true });
    await page.screenshot({ path: join(artifacts, name + ".png"), fullPage: true, animations: "disabled" });
  }
}

async function checkRole(browser, engine, role, width) {
  const context = await browser.newContext({ viewport: { width, height: 860 }, hasTouch: width < 400 });
  const page = await context.newPage();
  const route = (path) => new URL(`/${role}${path}`, origins[role]).href;
  const sendStatus = role === "child" ? 1 : 3;
  const recipientName = role === "child" ? "엄마" : "테스트자녀";
  const id = role === "child" ? "10002" : "10001";
  const imported = { recipientId: "10006", receiverName: "가져온 가족", maskedAccountNum: "••••", profileId: 1 };
  const standard = { recipientId: id, receiverName: recipientName, maskedAccountNum, profileId: 1 };
  const selected = width === 320 ? imported : standard;
  const receipt = { id: "fixture-receipt", status: "SUCCEEDED", receiverName: selected.receiverName, amountWon: 2100,
    senderBalanceWon: 47900, createdAt: "2026-12-08T10:00:00+09:00" };
  const writes = [];
  const lists = [];
  const errors = [];
  let family = "available";
  let manualLookups = 0;
  page.on("pageerror", (error) => errors.push(error.message));

  await context.route("**/api/**", (intercept) => {
    const request = intercept.request();
    const url = new URL(request.url());
    const path = url.pathname.replace(/^\/api\/(child|parent)/, "");
    const result = (response, status = 200, headers = undefined) => intercept.fulfill({
      status, headers, json: { success: status < 400, response },
    });
    if (path === "/auth/login") return result({ sn: 10009, name: "검증계정", profileId: 1, familyInfo: [] }, 200, signInHeaders);
    if (path === `/account/${sendStatus}`) return result({ accountNum: "270-1111-2222-01", balance: 50000 });
    if (path === "/v2/family-transfer-recipients") {
      lists.push(url.searchParams.get("sendStatus"));
      if (family === "unavailable") return result(null, 404);
      if (family === "empty") return result([]);
      return result([{ ...standard, accountNum: rawAccountNum }, imported]);
    }
    if (path === "/v2/transfer-recipient-lookups") {
      manualLookups++;
      assert.deepEqual(request.postDataJSON(), { receiverAccountNum: rawAccountNum.replaceAll("-", "") });
      return result({ receiverName: recipientName, maskedAccountNum });
    }
    if (path === "/v2/transfers") {
      writes.push({ body: request.postDataJSON(), key: request.headers()["idempotency-key"] });
      if (writes.length === 1) return intercept.abort("failed");
      return result(receipt, 201);
    }
    if (path === `/v2/transfers/${receipt.id}`) return result(receipt);
    return result([]);
  });

  try {
    await page.goto(route("/account/select"));
    await page.getByLabel("전화번호", { exact: true }).fill("010-0083-0000");
    await page.getByLabel("비밀번호", { exact: true }).fill("123456");
    await button(page, "로그인").click();
    await page.waitForURL(route("/account/select"));
    const list = page.getByRole("region", { name: "연결된 가족" });
    const recipient = list.getByRole("button", { name: `${selected.receiverName} ${selected.maskedAccountNum}`, exact: true });
    await recipient.waitFor();
    assert.equal(await list.getByRole("button").count(), 2);
    assert.equal(await list.getByText(rawAccountNum, { exact: false }).count(), 0);
    assert.deepEqual([...new Set(lists)], [String(sendStatus)]);
    assert.ok((await recipient.boundingBox()).height >= 44);
    assert.equal(await button(page, "계좌번호로 보내기").getAttribute("aria-expanded"), "false");
    await checkFit(page, `${engine}-${role}-${width}-family-recipients`);
    if (width === 320) await recipient.tap();
    else await recipient.press("Enter");
    assert.equal(manualLookups, 0);
    const input = page.getByLabel("보낼 금액 (원)", { exact: true });
    await input.pressSequentially("2100");
    assert.equal(await input.inputValue(), "2,100");
    await button(page, role === "child" ? "송금 검토" : "다음").click();
    assert.equal(writes.length, 0);
    await page.getByText(selected.maskedAccountNum, { exact: true }).waitFor();
    await checkFit(page, `${engine}-${role}-${width}-family-transfer-review`);
    await button(page, "보내기").click();
    await button(page, "같은 요청 다시 확인").click();
    await page.waitForURL(route(`/account/complete/${receipt.id}`));
    await page.getByText("2,100원", { exact: true }).waitFor();
    assert.equal(writes.length, 2);
    assert.ok(writes[0].key);
    assert.deepEqual(writes[0].body, { familyRecipientId: selected.recipientId, sendStatus, amountWon: 2100 });
    assert.deepEqual(writes[1], writes[0]);

    family = "unavailable";
    await page.goto(route("/account/select"));
    await page.getByText("가족 목록을 불러오지 못했어요.", { exact: true }).waitFor();
    await page.getByLabel("받는 계좌번호", { exact: true }).waitFor();
    family = "empty";
    await button(page, "가족 목록 다시 조회").click();
    await page.getByText("받을 수 있는 가족이 없어요.", { exact: true }).waitFor();
    await page.getByLabel("받는 계좌번호", { exact: true }).fill(rawAccountNum);
    await button(page, role === "child" ? "받는 계좌 확인" : "다음").click();
    await input.waitFor();
    assert.equal(manualLookups, 1);
    assert.equal(writes.length, 2);
    assert.deepEqual(errors, []);
    console.log(`PASS ${engine} ${role} ${width}px family selection, masked review, same-key retry, and manual fallback`);
  } finally {
    await context.close();
  }
}

async function main() {
  for (const [name, engine] of [["chromium", chromium], ["webkit", webkit]]) {
    const browser = await engine.launch();
    try {
      for (const width of [320, 1440]) {
        await Promise.all(Object.keys(origins).map((role) => checkRole(browser, name, role, width)));
      }
    } finally {
      await browser.close();
    }
  }
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
