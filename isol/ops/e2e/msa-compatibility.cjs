const assert = require("node:assert/strict");
const { createHash, randomUUID } = require("node:crypto");
const { copyFileSync, createReadStream, mkdtempSync, realpathSync, rmSync, statSync, writeFileSync } = require("node:fs");
const { join } = require("node:path");
const {
  assertDisposable, compose, instance, linkedFamily, monthQuery, mounts, request, runtime, service, waitUntilReady,
} = require("./isolation-support.cjs");

const roles = ["child", "parent"];
const independent = ["ledger", "market", "mission", "web"];
const executable = "/app.jar";
const instrument = process.env.ISOL_E2E_COMPAT_INSTRUMENT ?? "US:AX:SPY";

function runningJar(role) {
  const mount = mounts(role).find(({ Destination }) => Destination === executable);
  assert.equal(mount?.Type, "bind", `Expected a JAR bind mount for ${role}`);
  return realpathSync(mount.Source);
}

async function sha256(path) {
  const digest = createHash("sha256");
  for await (const bytes of createReadStream(path)) digest.update(bytes);
  return digest.digest("hex");
}

async function previousJar(role, current) {
  const variable = `ISOL_E2E_PREVIOUS_${role.toUpperCase()}_JAR`;
  const path = process.env[variable];
  assert.ok(path, `Set ${variable} to the previous release's bootJar.`);
  const resolved = realpathSync(path);
  assert.ok(resolved.endsWith(".jar") && statSync(resolved).isFile(), `${variable} must name a JAR file`);
  assert.notEqual(await sha256(resolved), await sha256(current), `${role} must run an actual previous build`);
  return resolved;
}

async function roleReady(selected = roles) {
  await waitUntilReady(async () => {
    await Promise.all(selected.map((role) => request(role, "/auth/main")));
  }, 45_000);
}

async function transferAndMission(family) {
  const { childLogin, parentLogin } = family;
  const child = { token: childLogin.token };
  const parent = { token: parentLogin.token };
  const receiver = (await request("child", "/account/1", child)).account;
  const sender = (await request("parent", "/account/3", parent)).account;
  assert.equal(receiver.balance, 0);
  assert.equal(sender.balance, 5_000_000);

  const legacy = await request("parent", "/account/transmit", {
    ...parent, data: { receiverAccountNum: receiver.accountNum, sendStatus: 3, amount: 211 },
  });
  assert.equal(legacy.account.balance, sender.balance - 211);
  assert.equal(legacy.account.amount, 211);
  const command = {
    ...parent, key: randomUUID(), status: 201, data: { receiverAccountNum: receiver.accountNum, sendStatus: 3, amountWon: 733 },
  };
  const first = await request("parent", "/v2/transfers", command);
  const replay = await request("parent", "/v2/transfers", command);
  assert.deepEqual(replay.account, first.account);

  const mission = await request("child", "/missions", {
    ...child, data: { childSn: childLogin.account.sn, parentsSn: parentLogin.account.sn, content: "이전 버전 미션", price: 500, dueDate: null },
  });
  assert.equal(mission.account.status, 1);
  assert.ok(Number.isSafeInteger(mission.account.id));
  return { transferId: first.account.id, missionId: mission.account.id, historyMonth: monthQuery() };
}

async function publicSnapshot(family, { transferId, missionId, historyMonth }) {
  const child = { token: family.childLogin.token };
  const parent = { token: family.parentLogin.token };
  const childId = family.childLogin.account.sn;
  const [spending, funding, overview, history, receipt, quote, childMission, guardianMission] = (await Promise.all([
    request("child", "/account/1", child),
    request("parent", "/account/3", parent),
    request("parent", `/account/find/${childId}`, parent),
    request("parent", `/account/history?${historyMonth}&status=3`, parent),
    request("parent", `/v2/transfers/${transferId}`, parent),
    request("child", `/v2/market/instruments/${encodeURIComponent(instrument)}/quote`, child),
    request("child", `/missions/${missionId}`, child),
    request("parent", `/missions/${missionId}`, parent),
  ])).map(({ account }) => account);
  assert.equal(spending.balance, 944);
  assert.equal(funding.balance, 4_999_056);
  for (const amount of [211, 733]) {
    assert.equal(history.filter((item) => item.direction === "DEBIT" && item.amount === amount).length, 1);
  }
  assert.equal(receipt.id, transferId);
  assert.equal(receipt.amountWon, 733);
  assert.equal(quote.instrumentId, instrument);
  assert.ok(Number(quote.price) > 0);
  assert.equal(childMission.id, missionId);
  assert.equal(guardianMission.status, 1);
  await request("child", `/v2/transfers/${transferId}`, { ...child, status: 404 });
  const { receivedAt, ...marketContract } = quote;
  assert.ok(receivedAt);
  return { spending, funding, overview, history, receipt, marketContract, childMission, guardianMission };
}

function assertLegacyFields(previous, current) {
  for (const field of Object.keys(previous)) {
    if (field.endsWith("Mission")) {
      for (const [name, value] of Object.entries(previous[field])) {
        assert.deepEqual(current[field][name], value, `Legacy mission field ${name}`);
      }
    } else {
      assert.deepEqual(current[field], previous[field], `Legacy response ${field}`);
    }
  }
}

async function main() {
  assertDisposable();
  const current = roles.map(runningJar);
  const previous = await Promise.all(roles.map((role, index) => previousJar(role, current[index])));
  const dependencies = independent.map(instance);
  const staging = mkdtempSync(join(runtime, ".compatibility-"));
  const file = join(staging, "previous-role-jars.json");
  const copies = roles.map((role) => join(staging, `previous-${role}.jar`));
  const previousVolumes = Object.fromEntries(roles.map((role, index) => [role, {
    volumes: [{ type: "bind", source: copies[index], target: executable, read_only: true, bind: { create_host_path: false } }],
  }]));
  let family;
  let fixture;
  let before;
  let swapStarted = false;
  let childRestored = false;
  try {
    previous.forEach((path, index) => copyFileSync(path, copies[index]));
    writeFileSync(file, JSON.stringify({ services: previousVolumes }), { mode: 0o600 });
    const olderRoles = compose([file]);
    swapStarted = true;
    olderRoles("up", "-d", "--no-deps", "--force-recreate", ...roles);
    await roleReady();
    assert.deepEqual(roles.map(runningJar), copies);
    assert.deepEqual(independent.map(instance), dependencies);
    family = await linkedFamily("호환자녀", "호환보호자");
    fixture = await transferAndMission(family);
    before = await publicSnapshot(family, fixture);
    console.log("PASS previous role JARs posted legacy and v2 transfers to the current ledger and used the current market");

    service("up", "-d", "--no-deps", "--force-recreate", "child");
    await roleReady(["child"]);
    assert.equal(runningJar("child"), current[0]);
    childRestored = true;
    assert.equal(runningJar("parent"), copies[1]);
    assertLegacyFields(before, await publicSnapshot(family, fixture));
    assert.deepEqual(independent.map(instance), dependencies);
    console.log("PASS current child and previous guardian JARs used the same data without a domain restart");
  } finally {
    if (swapStarted) {
      service("up", "-d", "--no-deps", "--force-recreate", ...(childRestored ? ["parent"] : roles));
      await roleReady();
      assert.deepEqual(roles.map(runningJar), current);
    }
    rmSync(staging, { recursive: true, force: true });
  }
  const after = await publicSnapshot(family, fixture);
  assertLegacyFields(before, after);
  assert.deepEqual(independent.map(instance), dependencies);
  console.log("PASS current role JARs preserved sessions, DTOs, receipts, and the legacy mission without restarting domain services");
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
