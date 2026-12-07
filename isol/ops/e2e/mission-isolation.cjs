const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const {
  assertDisposable, instance, linkedFamily, monthQuery, request, service, signIn, waitUntilReady,
} = require("./isolation-support.cjs");

const independent = ["child", "parent", "ledger", "market", "web"];

function missionFixture(family) {
  const childId = family.childLogin.account.sn;
  const parentId = family.parentLogin.account.sn;
  for (const id of [childId, parentId]) assert.ok(Number.isSafeInteger(id) && id > 0);
  const child = { token: family.childLogin.token };
  const parent = { token: family.parentLogin.token };
  const create = async (content, price) => {
    const { account } = await request("child", "/missions", {
      ...child, data: { childSn: childId, parentsSn: parentId, content, price, dueDate: null },
    });
    assert.equal(account.status, 1);
    assert.ok(Number.isSafeInteger(account.id) && account.id > 0);
    return account.id;
  };
  const answer = (role, id) => request(role, "/missions", {
    ...(role === "child" ? child : parent), method: "PUT", data: { id, childSn: childId, parentsSn: parentId, answer: true },
  }).then(({ account }) => account);
  const detail = (id) => request("parent", `/missions/${id}`, parent).then(({ account }) => account);
  const inbox = () => request("parent", "/notifications", parent).then(({ account }) => account);
  return { childId, parentId, child, parent, create, answer, detail, inbox };
}

function sql(statement) {
  return service("exec", "-T", "mysql", "sh", "-ec",
    'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -uroot --batch --skip-column-names -e "$1"',
    "isol-mission-e2e", statement);
}

function persistedNotices(id, fixture, sequence) {
  const filter = {
    _id: `mission_request:${id}`, receiverSerialNumber: fixture.parentId, childId: fixture.childId,
    targetType: "MISSION_REQUEST", targetId: String(id), missionEventSequence: sequence,
  };
  const count = service("exec", "-T", "mongo", "mongosh", "--norc", "--nodb", "--quiet", "--eval", `
    const store = new Mongo("mongodb://127.0.0.1:27017/notificationDatabase").getDB("notificationDatabase");
    store.auth("isol_api", process.env.MONGO_API_PASSWORD);
    print(store.getCollection("notification").countDocuments(${JSON.stringify(filter)}));
  `);
  return Number(count);
}

async function checkMissionOutage(family, fixture) {
  const createAllowance = () => request("child", "/v2/allowance/requests", {
    ...fixture.child, key: randomUUID(), status: 201, data: { parentId: fixture.parentId, amountWon: 1000, message: "격리 검증 용돈" },
  }).then(({ account }) => account.id);
  const hasAllowance = (inbox, id) => inbox.some(({ targetType, targetId, actionRequired }) =>
    targetType === "ALLOWANCE_REQUEST" && targetId === String(id) && actionRequired);
  const before = independent.map(instance);
  const missionBefore = instance("mission");
  const pending = `/missions/${fixture.childId}/pending`;
  await request("parent", pending, fixture.parent);
  const originalAllowance = await createAllowance();
  assert.ok(hasAllowance(await fixture.inbox(), originalAllowance));
  try {
    service("stop", "--timeout", "5", "mission");
    const [child, parent] = await Promise.all([signIn("child", family.child), signIn("parent", family.parent)]);
    await Promise.all([
      request("child", "/missions/pending", { token: child.token, status: 503 }),
      request("parent", pending, { token: parent.token, status: 503 }),
      request("child", "/account/1", { token: child.token }),
      request("parent", "/account/3", { token: parent.token }),
      request("child", "/v2/market/instruments?limit=1", { token: child.token }),
    ]);
    const currentAllowance = await createAllowance();
    const inbox = await fixture.inbox();
    assert.ok(hasAllowance(inbox, originalAllowance));
    assert.ok(hasAllowance(inbox, currentAllowance));
    assert.deepEqual(independent.map(instance), before);
  } finally {
    service("up", "-d", "--no-deps", "--force-recreate", "mission");
  }
  await waitUntilReady(() => Promise.all([
    request("parent", pending, fixture.parent),
    request("child", "/missions/pending", fixture.child),
  ]), 45_000);
  assert.notEqual(instance("mission"), missionBefore);
  assert.deepEqual(independent.map(instance), before);
  console.log("PASS account, market, logins and the allowance inbox stayed available during the mission outage");
}

async function checkOutbox(fixture) {
  const before = independent.map(instance);
  const missionBefore = instance("mission");
  let id;
  let sequence;
  let restartMission = false;
  try {
    service("stop", "--timeout", "5", "mongo");
    id = await fixture.create("알림 복구 미션", 0);
    await waitUntilReady(() => {
      sequence = Number(sql(`SELECT id FROM isol_mission.mission_outbox
        WHERE mission_id=${id} AND event_type='MISSION_REQUEST' AND delivered_at IS NULL AND attempts > 0`));
      assert.ok(Number.isSafeInteger(sequence) && sequence > 0, "Expected the unacknowledged event to survive an attempted delivery");
    }, 45_000);
    restartMission = true;
    service("stop", "--timeout", "5", "mission");
  } finally {
    try {
      service("start", "mongo");
    } finally {
      if (restartMission) service("up", "-d", "--no-deps", "--force-recreate", "mission");
    }
  }
  await waitUntilReady(() => {
    const delivered = sql(`SELECT COUNT(*) FROM isol_mission.mission_outbox WHERE id=${sequence} AND delivered_at IS NOT NULL`);
    assert.equal(delivered, "1");
    assert.equal(persistedNotices(id, fixture, sequence), 1);
  }, 45_000);
  // Query the persistent store before reading the inbox, which can reconcile a pending notice.
  const matching = (await fixture.inbox()).filter(({ targetType, targetId }) => targetType === "MISSION_REQUEST" && targetId === String(id));
  assert.equal(matching.length, 1);
  assert.equal(matching[0].actionRequired, true);
  assert.notEqual(instance("mission"), missionBefore);
  assert.deepEqual(independent.map(instance), before);
  console.log("PASS the mission and queued notification survived Mongo downtime and mission restart; one durable notice reached the guardian");
}

async function checkReward(fixture) {
  const price = 1000;
  const remaining = 500;
  const move = (role, amountWon) => request(role, "/v2/transfers", {
    ...(role === "child" ? fixture.child : fixture.parent), key: randomUUID(), status: 201,
    data: { familyRecipientId: String(role === "child" ? fixture.parentId : fixture.childId),
      sendStatus: role === "child" ? 1 : 3, amountWon },
  });
  const balances = async () => (await Promise.all([
    request("child", "/account/1", fixture.child), request("parent", "/account/3", fixture.parent),
  ])).map(({ account }) => account.balance);
  const historyMonth = monthQuery();
  const rewards = async () => (await Promise.all([
    request("child", `/account/history?${historyMonth}&status=1`, fixture.child),
    request("parent", `/account/history?${historyMonth}&status=3`, fixture.parent),
  ])).map(({ account }) => account.filter(({ messageCode }) => messageCode === 8));

  assert.deepEqual(await balances(), [0, 5_000_000]);
  await move("parent", 5_000_000 - remaining);
  const id = await fixture.create("보상 재시도 미션", price);
  assert.equal((await fixture.answer("parent", id)).status, 3);
  assert.equal((await fixture.answer("child", id)).status, 6);
  assert.equal((await fixture.answer("parent", id)).rewardStatus, "PENDING");
  await waitUntilReady(async () => {
    const failed = await fixture.detail(id);
    assert.equal(failed.rewardStatus, "FAILED");
    assert.equal(failed.status, 6);
    assert.ok(!failed.rewardReceiptId);
  });
  assert.deepEqual(await rewards(), [[], []]);
  assert.deepEqual(await balances(), [5_000_000 - remaining, remaining]);

  await move("child", price);
  const attempts = await Promise.all([fixture.answer("parent", id), fixture.answer("parent", id)]);
  for (const attempt of attempts) assert.ok(["PENDING", "PAID"].includes(attempt.rewardStatus));
  const paid = await waitUntilReady(async () => {
    const mission = await fixture.detail(id);
    assert.equal(mission.status, 4);
    assert.equal(mission.rewardStatus, "PAID");
    assert.ok(mission.rewardReceiptId);
    return mission;
  });
  assert.equal((await fixture.answer("parent", id)).rewardReceiptId, paid.rewardReceiptId);
  assert.match(paid.rewardReceiptId, /^[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}$/i);
  assert.equal(sql(`SELECT COUNT(*) FROM isol_external.isol_account_transfer
    WHERE actor_id=${fixture.parentId} AND operation='PAYOUT'
    AND request_key=SHA2('mission:reward:${id}', 256) AND id='${paid.rewardReceiptId}'`), "1");
  assert.deepEqual(await balances(), [5_000_000 - remaining, remaining]);
  const [credit, debit] = await rewards();
  assert.deepEqual(credit.map(({ amount, direction }) => [amount, direction]), [[price, "CREDIT"]]);
  assert.deepEqual(debit.map(({ amount, direction }) => [amount, direction]), [[price, "DEBIT"]]);
  console.log("PASS insufficient balance left the mission retryable; simultaneous approvals and replay paid one reward exactly once");
}

async function main() {
  assertDisposable();
  const family = await linkedFamily("격리자녀", "격리보호자");
  const fixture = missionFixture(family);
  await checkMissionOutage(family, fixture);
  await checkOutbox(fixture);
  await checkReward(fixture);
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
