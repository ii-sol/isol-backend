const assert = require('node:assert/strict');
const { randomInt } = require('node:crypto');
const { mkdir } = require('node:fs/promises');
const { join } = require('node:path');
const { chromium, webkit } = require('playwright');

const base = new URL(process.env.ISOL_E2E_BASE_URL || 'http://127.0.0.1:41810');
if (process.env.ISOL_E2E_ISOLATED !== '1' || !['127.0.0.1', 'localhost', '[::1]'].includes(base.hostname) || base.pathname !== '/') {
  throw new Error('Use ISOL_E2E_ISOLATED=1 with a loopback URL for the disposable iSOL test deployment.');
}
const origin = base.origin;
const secret = '120764';
const screens = process.env.ISOL_E2E_SCREENSHOTS;
const buttons = (page, name) => page.getByRole('button', { name, exact: true });

async function api(request, role, path, { bearer, ...options } = {}) {
  const headers = bearer ? { Authorization: bearer.startsWith('Bearer ') ? bearer : 'Bearer ' + bearer } : {};
  const response = await request.fetch(origin + '/api/' + role + path, { ...options, headers });
  const body = await response.json();
  assert.ok(response.ok() && body.success, role + ' ' + path + ' returned ' + response.status() + ' ' + JSON.stringify(body.error));
  return { data: body.response, headers: response.headers() };
}

async function fixture(request, role, name) {
  const phoneNum = '010-083' + (role === 'parent' ? '1' : '2') + '-' + randomInt(1000, 9999);
  await api(request, role, '/auth/join', {
    method: 'POST', data: { phoneNum, name, birthDate: '2010-10-01', accountInfo: secret, profileId: 1 },
  });
  const result = await api(request, role, '/auth/login', {
    method: 'POST', data: { phoneNum, accountInfo: secret },
  });
  assert.ok(result.data.sn >= 10000 && result.data.sn < 1000000000);
  return { id: result.data.sn, phoneNum, token: result.headers.authorization, name };
}

async function login(page, role, user, nextPath) {
  await page.goto(origin + '/' + role + '/login');
  await page.getByLabel('전화번호', { exact: true }).fill(user.phoneNum);
  await page.getByLabel('비밀번호', { exact: true }).fill(secret);
  await buttons(page, '로그인').click();
  await page.waitForURL(origin + '/' + role + '/');
  if (role === 'child') await childHomeReady(page);
  if (nextPath) await page.goto(origin + '/' + role + nextPath);
}

async function childHomeReady(page) {
  await page.getByRole('heading', { name: '용돈 계좌', exact: true }).waitFor();
  await page.waitForFunction(() => !document.querySelector('.child-home [aria-busy="true"]'));
}

async function title(page, name, role) {
  const expected = name + ' · iSOL ' + (role === 'child' ? '자녀' : '보호자');
  await page.waitForFunction((label) => document.title === label, expected);
}

async function save(page, role, name, width, engine) {
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), width, role + ' ' + name + ' overflow');
  if (screens) await page.screenshot({ path: join(screens, engine + '-' + role + '-' + width + '-' + name + '.png'), fullPage: true });
}

async function chooseNoDeadline(page) {
  await page.getByRole('button', { name: /미션 완료일.*완료일 선택/ }).click();
  await buttons(page, '완료일 없이 요청하기').click();
  await buttons(page, '확인').click();
}

async function routeShell(page, role, width, engine) {
  const src = await page.locator('link[rel="icon"][type="image/png"]').getAttribute('href');
  assert.ok(src.startsWith('/' + role + '/'));
  const icon = await page.request.get(origin + src);
  assert.equal(icon.status(), 200);
  assert.equal((await icon.body()).subarray(0, 8).toString('hex'), '89504e470d0a1a0a');
  await page.goto(origin + '/' + role + '/not-a-page-e2e');
  await title(page, '페이지를 찾을 수 없어요', role);
  await page.getByRole('heading', { name: '페이지를 찾을 수 없어요.' }).waitFor();
  await save(page, role, 'not-found', width, engine);
  await page.getByRole('link', { name: '홈으로', exact: true }).click();
  await title(page, '홈', role);
  if (role === 'child') await childHomeReady(page);
}

async function verify(engine, browserType, width) {
  const browser = await browserType.launch();
  try {
    const context = await browser.newContext({ viewport: { width, height: 860 }, hasTouch: width <= 390 });
    const child = await fixture(context.request, 'child', '검증자녀');
    const guardian = await fixture(context.request, 'parent', '검증보호자');
    const childPage = await context.newPage();
    const parentPage = await context.newPage();
    const errors = [];
    for (const page of [childPage, parentPage]) {
      page.on('pageerror', (error) => errors.push(error.message));
      page.on('dialog', (dialog) => dialog.accept());
      page.setDefaultTimeout(10000);
    }

    await login(childPage, 'child', child, '/mission/create');
    await login(parentPage, 'parent', guardian);
    await title(childPage, '미션 요청하기', 'child');
    await title(parentPage, '홈', 'parent');
    await childPage.getByLabel('미션 내용').fill('심부름 하기');
    await chooseNoDeadline(childPage);
    await buttons(childPage, '다음').click();
    await title(childPage, '미션 보상 입력', 'child');
    for (const digit of ['5', '00', '00']) await buttons(childPage, digit).click();
    await childPage.getByText('50,000 원', { exact: true }).waitFor();
    await buttons(childPage, '다음').click();
    await title(childPage, '미션을 요청할 보호자', 'child');
    await childPage.getByText('연결된 보호자가 없어요.', { exact: false }).waitFor();
    assert.ok(await buttons(childPage, '요청하기').isDisabled());
    await childPage.getByRole('link', { name: '보호자 연결하기' }).click();
    await title(childPage, '보호자 연결', 'child');

    // Link through the real API while both original sessions still have an empty family.
    await api(context.request, 'child', '/users', {
      bearer: child.token, method: 'POST', data: { phoneNum: guardian.phoneNum, parentsAlias: '엄마' },
    });
    await buttons(childPage, '뒤로 가기').click();
    await title(childPage, '미션을 요청할 보호자', 'child');
    const guardianButton = childPage.getByRole('button', { name: '엄마 보호자', exact: true });
    await guardianButton.click();
    assert.equal(await guardianButton.getAttribute('aria-pressed'), 'true');
    await childPage.getByText('50,000원', { exact: true }).waitFor();
    await save(childPage, 'child', 'mission-recipient', width, engine);
    const created = childPage.waitForResponse((r) => r.url().endsWith('/api/child/missions') && r.request().method() === 'POST');
    await buttons(childPage, '요청하기').click();
    const outgoing = (await (await created).json()).response;
    assert.equal(outgoing?.status, 1);
    assert.equal(outgoing.dueDate, null);
    assert.equal(outgoing.parentsSn, guardian.id);
    await title(childPage, '미션 요청 완료', 'child');
    await childPage.getByText('엄마 님에게', { exact: true }).waitFor();
    await buttons(childPage, '완료').click();

    await parentPage.goto(origin + '/parent/mission');
    const pick = buttons(parentPage, child.name);
    if (await pick.isVisible()) await pick.click();
    else await pick.click({ timeout: 3000 }).catch(() => {});
    await parentPage.getByRole('link', { name: '심부름 하기 상세' }).click();
    await title(parentPage, '미션 요청 상세', 'parent');
    const accepted = parentPage.waitForResponse((r) => r.url().endsWith('/api/parent/missions') && r.request().method() === 'PUT');
    await buttons(parentPage, '수락').click();
    assert.equal((await (await accepted).json()).response?.status, 3);

    await childPage.goto(origin + '/child/mission/' + outgoing.id);
    await childPage.getByRole('heading', { name: '심부름 하기' }).waitFor();
    await childPage.getByText('완료일 없음', { exact: true }).waitFor();
    const completion = childPage.waitForResponse((r) => r.url().endsWith('/api/child/missions') && r.request().method() === 'PUT');
    await buttons(childPage, '완료하기').click();
    assert.equal((await (await completion).json()).response?.status, 6);

    // Reverse the roles, then confirm a rejected request remains in both histories.
    await parentPage.goto(origin + '/parent/mission/create');
    await parentPage.getByLabel('미션', { exact: true }).fill('책 정리하기');
    const price = parentPage.getByLabel('금액', { exact: true });
    await price.fill('20000');
    assert.equal(await price.inputValue(), '20,000');
    await chooseNoDeadline(parentPage);
    const sent = parentPage.waitForResponse((r) => r.url().endsWith('/api/parent/missions') && r.request().method() === 'POST');
    await buttons(parentPage, '요청하기').click();
    const incoming = (await (await sent).json()).response;
    assert.equal(incoming?.status, 2);
    assert.equal(incoming.price, 20000);
    await childPage.goto(origin + '/child/mission');
    await childPage.getByRole('link', { name: '책 정리하기 상세' }).waitFor();
    await childPage.goto(origin + '/child/mission/request/receive/' + incoming.id);
    await title(childPage, '받은 미션 상세', 'child');
    await childPage.getByRole('heading', { name: '책 정리하기' }).waitFor();
    const rejected = childPage.waitForResponse((r) => r.url().endsWith('/api/child/missions') && r.request().method() === 'PUT');
    await buttons(childPage, '거절').click();
    assert.equal((await (await rejected).json()).response?.status, 5);
    const history = await api(context.request, 'parent', '/missions/' + incoming.id, { bearer: guardian.token });
    assert.equal(history.data.status, 5);

    // Test an actual lazy route delay so the screenshot checks the loading shell rather than a finished page.
    let release;
    const blocked = new Promise((resolve) => { release = resolve; });
    await childPage.route(/\/assets\/Practice-[^/]+\.js$/, async (route) => {
      await blocked;
      return route.continue();
    });
    await childPage.goto(origin + '/child/education/practice', { waitUntil: 'domcontentloaded' });
    try {
      await childPage.getByRole('status', { name: '화면을 불러오는 중이에요' }).waitFor({ timeout: 5000 });
      await save(childPage, 'child', 'skeleton', width, engine);
    } finally { release(); }
    await title(childPage, '생활 금융 연습', 'child');
    await childPage.getByRole('heading', { name: '생활 금융 연습' }).waitFor();
    await routeShell(childPage, 'child', width, engine);
    await routeShell(parentPage, 'parent', width, engine);
    assert.deepEqual(errors, []);
    console.log(engine + ' ' + width + 'px: five-digit mission round trips, amount formatting, lazy skeleton, favicon and route title passed');
  } finally {
    await browser.close();
  }
}

(async () => {
  if (screens) await mkdir(screens, { recursive: true });
  for (const [type, engine, width] of [['chromium', chromium, 320], ['webkit', webkit, 1440]]) {
    await verify(type, engine, width);
  }
})().catch((error) => { console.error(error.message); process.exitCode = 1; });
