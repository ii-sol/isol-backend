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
const expectReward = process.env.ISOL_E2E_EXPECT_MISSION_REWARD === '1';
const buttons = (page, name) => page.getByRole('button', { name, exact: true });

async function api(request, role, path, { bearer, ...options } = {}) {
  const headers = bearer ? { Authorization: bearer.startsWith('Bearer ') ? bearer : 'Bearer ' + bearer } : {};
  const response = await request.fetch(origin + '/api/' + role + path, { ...options, headers });
  const body = await response.json().catch(() => {
    throw new Error(role + ' ' + path + ' returned HTTP ' + response.status() + ' without a JSON response');
  });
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

async function openMissionNotification(page, message, id, childId, section = '처리할 요청') {
  const notice = page.getByRole('region', { name: section }).getByRole('link', { name: message });
  await notice.waitFor({ timeout: 25_000 });
  await notice.click();
  await page.waitForURL((url) => url.pathname === `/parent/mission/request/receive/${id}` && url.searchParams.get('childId') === String(childId));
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
    await buttons(childPage, '추천 미션').click();
    const childSuggestions = childPage.getByRole('dialog', { name: '추천 미션' });
    await buttons(childSuggestions, '공부하기').click();
    await buttons(childSuggestions, '책 읽기').waitFor();
    await buttons(childSuggestions, '집안일 돕기').click();
    await save(childPage, 'child', 'mission-suggestions', width, engine);
    await buttons(childSuggestions, '심부름 하기').click();
    assert.equal(await childPage.getByLabel('미션 내용').inputValue(), '심부름 하기');
    await buttons(childPage, '취소').click();
    const draftCancel = childPage.getByRole('dialog', { name: '미션 작성을 취소할까요?' });
    await buttons(draftCancel, '계속 작성').click();
    assert.equal(await childPage.getByLabel('미션 내용').inputValue(), '심부름 하기');
    await chooseNoDeadline(childPage);
    await buttons(childPage, '다음').click();
    await title(childPage, '미션 보상 입력', 'child');
    const reward = childPage.getByLabel('보상 금액');
    await buttons(childPage, '00').click();
    assert.equal(await buttons(childPage, '다음').isDisabled(), true);
    await reward.fill('5000');
    assert.equal(await reward.inputValue(), '5,000');
    await buttons(childPage, '마지막 숫자 지우기').click();
    assert.equal(await reward.inputValue(), '500');
    await buttons(childPage, '00').click();
    assert.equal(await reward.inputValue(), '50,000');
    const keypad = await childPage.getByRole('group', { name: '숫자 키패드' }).boundingBox();
    assert.ok(keypad && keypad.width <= 440, 'The keypad stays grouped on desktop');
    await save(childPage, 'child', 'mission-reward', width, engine);
    await buttons(childPage, '뒤로 가기').click();
    await buttons(childPage, '다음').click();
    assert.equal(await reward.inputValue(), '50,000');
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
    await parentPage.goto(origin + '/parent/');
    const homeRequests = parentPage.getByRole('region', { name: '확인할 요청' });
    const created = childPage.waitForResponse((r) => r.url().endsWith('/api/child/missions') && r.request().method() === 'POST');
    await buttons(childPage, '요청하기').click();
    const outgoing = (await (await created).json()).response;
    assert.equal(outgoing?.status, 1);
    assert.equal(outgoing.dueDate, null);
    assert.equal(outgoing.parentsSn, guardian.id);
    await title(childPage, '미션 요청 완료', 'child');
    await childPage.getByText('엄마 님에게', { exact: true }).waitFor();
    await buttons(childPage, '완료').click();

    await homeRequests.getByRole('link', { name: /님이 미션을 요청했어요/ }).waitFor({ timeout: 25_000 });
    await save(parentPage, 'parent', 'home-actionable-mission', width, engine);
    await openMissionNotification(parentPage, /님이 미션을 요청했어요/, outgoing.id, child.id, '확인할 요청');
    await title(parentPage, '미션 요청 상세', 'parent');
    const accepted = parentPage.waitForResponse((r) => r.url().endsWith('/api/parent/missions') && r.request().method() === 'PUT');
    await buttons(parentPage, '수락').click();
    assert.equal((await (await accepted).json()).response?.status, 3);

    await childPage.goto(origin + '/child/mission/' + outgoing.id);
    await childPage.getByRole('heading', { name: '심부름 하기' }).waitFor();
    await childPage.getByText('완료일 없음', { exact: true }).waitFor();
    await parentPage.goto(origin + '/parent/notification');
    await buttons(childPage, '완료하기').click();
    const completionReview = childPage.getByRole('region', { name: '미션을 완료했나요?' });
    await save(childPage, 'child', 'mission-completion-review', width, engine);
    await buttons(completionReview, '돌아가기').click();
    await completionReview.waitFor({ state: 'hidden' });
    await buttons(childPage, '완료하기').click();
    const completion = childPage.waitForResponse((r) => r.url().endsWith('/api/child/missions') && r.request().method() === 'PUT');
    await buttons(completionReview, '완료 요청 보내기').click();
    assert.equal((await (await completion).json()).response?.status, 6);
    await openMissionNotification(parentPage, /님이 미션 완료 확인을 요청했어요/, outgoing.id, child.id);
    await parentPage.getByRole('heading', { name: '미션 완료 확인' }).waitFor();
    await buttons(parentPage, '완료 확인').click();
    const [reviewed] = await Promise.all([
      parentPage.waitForResponse((r) => r.url().endsWith('/api/parent/missions') && r.request().method() === 'PUT'),
      buttons(parentPage.getByRole('group', { name: '미션 처리 확인' }), '확인').click(),
    ]);
    const approval = (await reviewed.json()).response;
    let completedMission = approval;
    if (expectReward) {
      assert.equal(approval?.status, 6);
      assert.equal(approval.rewardStatus, 'PENDING');
    }
    if (approval?.rewardStatus === 'PENDING') {
      await parentPage.bringToFront();
      await parentPage.getByText('보상 지급 완료', { exact: true }).waitFor({ timeout: 25_000 });
      await save(parentPage, 'parent', 'mission-reward-paid', width, engine);
      completedMission = (await api(context.request, 'parent', '/missions/' + outgoing.id, { bearer: guardian.token })).data;
      assert.equal(completedMission.rewardStatus, 'PAID');
      assert.ok(completedMission.rewardReceiptId);
      await parentPage.getByRole('link', { name: '입출금 내역', exact: true }).click();
      await childPage.goto(origin + '/child/');
      await childPage.getByRole('link', { name: '계좌 입출금 내역', exact: true }).click();
      for (const [page, role, direction] of [[childPage, 'child', '+'], [parentPage, 'parent', '−']]) {
        await page.getByText('미션 보상', { exact: true }).waitFor();
        await page.getByText(direction + '50,000원', { exact: true }).waitFor();
        await save(page, role, 'mission-reward-history', width, engine);
      }
    }
    assert.equal(completedMission?.status, 4);
    assert.ok(completedMission.completeDate);

    // Reverse the roles, then confirm a rejected request remains in both histories.
    await parentPage.goto(origin + '/parent/mission/create');
    await parentPage.getByRole('heading', { name: child.name, exact: true }).waitFor();
    await buttons(parentPage, '추천 미션').click();
    const parentSuggestions = parentPage.getByRole('dialog', { name: '추천 미션' });
    await buttons(parentSuggestions, '공부하기').click();
    await buttons(parentSuggestions, '책 읽기').click();
    assert.equal(await parentPage.getByLabel('미션', { exact: true }).inputValue(), '책 읽기');
    await parentPage.getByLabel('미션', { exact: true }).fill('책 정리하기');
    const price = parentPage.getByLabel('금액', { exact: true });
    await price.fill('20000');
    assert.equal(await price.inputValue(), '20,000');
    await chooseNoDeadline(parentPage);
    assert.ok(await buttons(parentPage, '요청하기').evaluate((button) => parseFloat(getComputedStyle(button).fontSize)) >= 15);
    await save(parentPage, 'parent', 'mission-create', width, engine);
    const sent = parentPage.waitForResponse((r) => r.url().endsWith('/api/parent/missions') && r.request().method() === 'POST');
    await buttons(parentPage, '요청하기').click();
    const incoming = (await (await sent).json()).response;
    assert.equal(incoming?.status, 2);
    assert.equal(incoming.price, 20000);
    await title(parentPage, '미션 전송 완료', 'parent');
    await parentPage.getByRole('heading', { name: child.name + '님에게 미션을 보냈어요' }).waitFor();
    await buttons(parentPage, '미션 관리로').click();
    const sentMissions = parentPage.getByRole('region', { name: '보낸 미션' });
    await sentMissions.getByRole('link', { name: '책 정리하기 상세' }).click();
    await parentPage.getByText('자녀 응답 대기', { exact: true }).waitFor();
    await childPage.goto(origin + '/child/mission');
    await childPage.getByRole('link', { name: '책 정리하기 상세' }).waitFor();
    await childPage.goto(origin + '/child/mission/request/receive/' + incoming.id);
    await title(childPage, '받은 미션 상세', 'child');
    await childPage.getByRole('heading', { name: '책 정리하기' }).waitFor();
    const rejected = childPage.waitForResponse((r) => r.url().endsWith('/api/child/missions') && r.request().method() === 'PUT');
    await buttons(childPage, '거절').click();
    const cancelledMission = (await (await rejected).json()).response;
    assert.equal(cancelledMission?.status, 5);
    assert.ok(cancelledMission.completeDate);
    const history = await api(context.request, 'parent', '/missions/' + incoming.id, { bearer: guardian.token });
    assert.equal(history.data.status, 5);

    for (const [page, role] of [[childPage, 'child'], [parentPage, 'parent']]) {
      await page.goto(origin + '/' + role + '/mission/history');
      const records = page.getByRole('list', { name: '지난 미션' });
      const statusFilters = page.getByRole('group', { name: '기록 상태 필터' });
      await buttons(statusFilters, '완료').click();
      await records.getByRole('link', { name: /심부름 하기.*50,000원/ }).waitFor();
      assert.equal(await records.getByRole('link', { name: /책 정리하기/ }).count(), 0);
      await buttons(statusFilters, '취소').click();
      await records.getByRole('link', { name: /책 정리하기.*20,000원/ }).waitFor();
      assert.equal(await records.getByRole('link', { name: /심부름 하기/ }).count(), 0);
      await save(page, role, 'mission-history', width, engine);
    }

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
    console.log(engine + ' ' + width + 'px: guardian home delivery, mission review and reward, sent and past records, amount formatting, lazy skeleton, favicon and route title passed');
  } finally {
    await browser.close();
  }
}

(async () => {
  if (screens) await mkdir(screens, { recursive: true });
  for (const [type, engine, width] of [['chromium', chromium, 320], ['webkit', webkit, 1440]]) {
    await verify(type, engine, width);
  }
})().catch((error) => { console.error(error); process.exitCode = 1; });
