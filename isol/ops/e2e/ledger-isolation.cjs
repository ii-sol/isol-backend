const assert = require("node:assert/strict");
const { execFileSync } = require("node:child_process");
const { randomInt, randomUUID } = require("node:crypto");
const { setTimeout: wait } = require("node:timers/promises");

const origin = new URL(process.env.ISOL_E2E_BASE_URL ?? "http://127.0.0.1:41810");
const runtime = process.env.ISOL_E2E_RUNTIME;
const project = process.env.ISOL_E2E_PROJECT ?? "isol-e2e-money";
const checkMarket = process.env.ISOL_E2E_CHECK_MARKET === "1";
const context = process.env.ISOL_E2E_DOCKER_CONTEXT ?? "colima-isol";
const compose = ["--context", context, "compose", "-p", project];
for (const file of (process.env.ISOL_E2E_COMPOSE_FILES ?? "compose.yaml").split(",")) {
  compose.push("-f", file);
}

assert.equal(process.env.ISOL_E2E_ISOLATED, "1", "Run against a disposable deployment.");
assert.equal(origin.protocol, "http:");
assert.equal(origin.hostname, "127.0.0.1");
assert.ok(origin.port && origin.port !== "41800");
assert.match(project, /^isol-e2e-[a-z0-9-]+$/);
assert.ok(runtime, "Set ISOL_E2E_RUNTIME to the disposable deployment directory.");

function docker(args) {
  return execFileSync("docker", args, {
    cwd: runtime, encoding: "utf8", timeout: 45_000, env: { ...process.env, ISOL_WEB_PORT: origin.port },
  }).trim();
}

function service(...args) {
  return docker([...compose, ...args]);
}

function instance(role) {
  const id = service("ps", "--quiet", role);
  assert.ok(id, `${role} container must be running`);
  return docker(["--context", context, "inspect", "--format", "{{.Id}} {{.State.StartedAt}}", id]);
}

function networks(role) {
  return Object.keys(JSON.parse(docker(["--context", context, "inspect", "--format",
    "{{json .NetworkSettings.Networks}}", service("ps", "--quiet", role)])));
}

async function request(role, path, { data, token, key, status = 200 } = {}) {
  const response = await fetch(new URL(`/api/${role}${path}`, origin), {
    method: data ? "POST" : "GET",
    headers: {
      ...(data && { "Content-Type": "application/json" }),
      ...(token && { Authorization: token }),
      ...(key && { "Idempotency-Key": key }),
    },
    body: data ? JSON.stringify(data) : undefined,
    signal: AbortSignal.timeout(7000),
  });
  assert.equal(response.status, status, `${role} ${path}`);
  const result = await response.json();
  assert.equal(result.success, status < 400);
  return { account: result.response, token: response.headers.get("authorization") };
}

function signIn(role, credentials) {
  return request(role, "/auth/login", { data: credentials });
}

async function waitUntilReady(check) {
  const deadline = Date.now() + 30_000;
  for (;;) {
    try {
      await check();
      return;
    } catch (error) {
      if (Date.now() >= deadline) throw error;
      await wait(600);
    }
  }
}

async function enroll(role, name, status = 200) {
  const credentials = { phoneNum: `010-0083-${String(randomInt(10_000)).padStart(4, "0")}`, accountInfo: "618967" };
  const signup = await request(role, "/auth/join", { data: { ...credentials, name, birthDate: "2012-02-29", profileId: 1 }, status });
  if (status === 202) assert.match(signup.account, /로그인/);
  return credentials;
}

function checkLedgerTls() {
  const path = "/internal/account/v1/accounts";
  const location = "https://ledger:8083" + path;
  const ca = "/run/isol/ledger-ca.crt";
  const curl = (...args) => service("exec", "-T", "child", "curl", "-s", "-o", "/dev/null", "-w", "%{http_code}",
    "--max-time", "4", "-X", "POST", ...args);
  assert.equal(curl("--cacert", ca, location), "401");
  assert.throws(() => curl(location), { status: 60 });
  assert.throws(() => curl("--cacert", ca, "--connect-to", "wrong-name:8083:ledger:8083",
    "https://wrong-name:8083" + path), { status: 60 });

  const ledgerNetworks = networks("ledger");
  assert.equal(networks("web").some((network) => ledgerNetworks.includes(network)), false);
}

async function main() {
  assert.equal(service("port", "web", "80"), `127.0.0.1:${origin.port}`);
  checkLedgerTls();
  const child = await enroll("child", "원장자녀");
  const parent = await enroll("parent", "원장보호자");
  const childLogin = await signIn("child", child);
  await request("child", "/users", { token: childLogin.token, data: { phoneNum: parent.phoneNum, parentsAlias: "보호자" } });
  const parentLogin = await signIn("parent", parent);
  assert.ok(childLogin.token && parentLogin.token);
  const childAccount = await request("child", "/account/1", { token: childLogin.token });
  assert.equal(childAccount.account.balance, 0);
  assert.equal((await request("parent", "/account/3", { token: parentLogin.token })).account.balance, 5_000_000);
  const roles = ["child", "parent", "web"];
  const instances = roles.map(instance);
  const oldLedger = instance("ledger");
  const transfer = { token: parentLogin.token, key: randomUUID(),
    data: { receiverAccountNum: childAccount.account.accountNum, sendStatus: 3, amountWon: 4242 } };
  let pendingChild;
  let pendingGuardian;

  try {
    service("stop", "--timeout", "5", "ledger");
    const [childOffline, parentOffline] = await Promise.all([signIn("child", child), signIn("parent", parent)]);
    await Promise.all([
      request("child", "/missions/pending", { token: childOffline.token }),
      request("parent", `/missions/${childLogin.account.sn}/pending`, { token: parentOffline.token }),
      request("parent", "/v2/transfers", { ...transfer, status: 503 }),
      ...(checkMarket ? [request("child", "/v2/market/instruments?limit=1", { token: childOffline.token })] : []),
    ]);
    assert.equal((await request("child", "/account/1", { token: childOffline.token })).account.balance, 0);
    assert.equal((await request("parent", "/account/3", { token: parentOffline.token })).account.balance, 5_000_000);
    assert.equal(childOffline.account.accountSetup, undefined);
    assert.equal(parentOffline.account.accountSetup, undefined);
    [pendingChild, pendingGuardian] = await Promise.all([
      enroll("child", "복구자녀", 202), enroll("parent", "복구보호자", 202),
    ]);
    const invalid = await request("parent", "/auth/login", { data: { ...pendingGuardian, accountInfo: "000000" }, status: 401 });
    assert.equal(invalid.token, null);
    const [childPending, parentPending] = await Promise.all([signIn("child", pendingChild), signIn("parent", pendingGuardian)]);
    assert.ok(childPending.token && parentPending.token);
    assert.equal(childPending.account.accountSetup, "PENDING");
    assert.equal(parentPending.account.accountSetup, "PENDING");
    assert.deepEqual(roles.map(instance), instances);
    console.log("PASS mission lists and both logins stayed available; signup deferred account opening while the ledger was stopped");
  } finally {
    service("up", "-d", "--no-deps", "--force-recreate", "ledger");
  }

  await waitUntilReady(checkLedgerTls);
  const confirmed = await request("parent", "/v2/transfers", { ...transfer, status: 201 });
  const replay = await request("parent", "/v2/transfers", { ...transfer, status: 201 });
  const saved = await request("parent", `/v2/transfers/${confirmed.account.id}`, { token: parentLogin.token });
  assert.deepEqual(replay.account, confirmed.account);
  assert.deepEqual(saved.account, confirmed.account);
  assert.equal(confirmed.account.amountWon, 4242);
  assert.equal((await request("child", "/account/1", { token: childLogin.token })).account.balance, 4242);
  assert.equal((await request("parent", "/account/3", { token: parentLogin.token })).account.balance, 4_995_758);
  assert.notEqual(instance("ledger"), oldLedger);
  assert.deepEqual(roles.map(instance), instances);
  console.log("PASS independent ledger replacement, authenticated TLS, and one receipt for the retried transfer");

  const [childRestored, parentRestored, parentReplay] = await Promise.all([
    signIn("child", pendingChild), signIn("parent", pendingGuardian), signIn("parent", pendingGuardian),
  ]);
  for (const session of [childRestored, parentRestored, parentReplay]) {
    assert.ok(session.token);
    assert.equal(session.account.accountSetup, undefined);
  }
  assert.equal((await request("parent", "/account/3", { token: parentRestored.token })).account.balance, 5_000_000);
  const childBalances = await Promise.all([1, 2].map((type) => request("child", `/account/${type}`, { token: childRestored.token })));
  assert.deepEqual(childBalances.map(({ account }) => account.balance), [0, 0]);
  const [year, month] = new Date().toLocaleDateString("sv-SE", { timeZone: "Asia/Seoul" }).split("-");
  const history = await request("parent", `/account/history?year=${year}&month=${month}&status=3`, { token: parentRestored.token });
  assert.deepEqual(history.account.filter((row) => row.messageCode === 7).map((row) => row.amount), [5_000_000]);
  console.log("PASS login recovered all deferred accounts and applied exactly one welcome credit after a concurrent retry");

  if (checkMarket) {
    const marketNetworks = networks("market");
    assert.ok(!networks("web").some((network) => marketNetworks.includes(network)));
    assert.ok(!networks("ledger").some((network) => marketNetworks.includes(network)));
    const currentLedger = instance("ledger");
    try {
      service("stop", "--timeout", "5", "market");
      const [childOffline, parentOffline] = await Promise.all([signIn("child", child), signIn("parent", parent)]);
      await Promise.all([
        request("child", "/v2/market/instruments?limit=1", { token: childOffline.token, status: 503 }),
        request("child", "/missions/pending", { token: childOffline.token }),
        request("parent", `/missions/${childLogin.account.sn}/pending`, { token: parentOffline.token }),
        request("parent", `/v2/transfers/${confirmed.account.id}`, { token: parentOffline.token }),
      ]);
      assert.equal((await request("child", "/account/1", { token: childOffline.token })).account.balance, 4242);
    } finally {
      service("up", "-d", "--no-deps", "market");
    }
    await waitUntilReady(() => request("child", "/v2/market/instruments?limit=1", { token: childLogin.token }));
    assert.deepEqual(roles.map(instance), instances);
    assert.equal(instance("ledger"), currentLedger);
    console.log("PASS market outage and recovery leave both role APIs, account reads and the ledger available");
  }
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
