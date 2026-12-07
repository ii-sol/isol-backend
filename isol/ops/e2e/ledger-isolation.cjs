const assert = require("node:assert/strict");
const { execFileSync } = require("node:child_process");
const { randomInt, randomUUID } = require("node:crypto");
const { setTimeout: wait } = require("node:timers/promises");

const origin = new URL(process.env.ISOL_E2E_BASE_URL ?? "http://127.0.0.1:41810");
const runtime = process.env.ISOL_E2E_RUNTIME;
const project = process.env.ISOL_E2E_PROJECT ?? "isol-e2e-money";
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

async function enroll(role, name) {
  const credentials = { phoneNum: `010-0083-${String(randomInt(10_000)).padStart(4, "0")}`, accountInfo: "618967" };
  await request(role, "/auth/join", { data: { ...credentials, name, birthDate: "2012-02-29", profileId: 1 } });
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

  const networks = (role) => Object.keys(JSON.parse(docker(["--context", context, "inspect", "--format",
    "{{json .NetworkSettings.Networks}}", service("ps", "--quiet", role)])));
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

  try {
    service("stop", "--timeout", "5", "ledger");
    const [childOffline, parentOffline] = await Promise.all([signIn("child", child), signIn("parent", parent)]);
    await Promise.all([
      request("child", "/missions/pending", { token: childOffline.token }),
      request("parent", `/missions/${childLogin.account.sn}/pending`, { token: parentOffline.token }),
      request("parent", "/v2/transfers", { ...transfer, status: 503 }),
    ]);
    assert.equal((await request("child", "/account/1", { token: childOffline.token })).account.balance, 0);
    assert.equal((await request("parent", "/account/3", { token: parentOffline.token })).account.balance, 5_000_000);
    assert.deepEqual(roles.map(instance), instances);
    console.log("PASS two role logins and mission lists stayed available while the ledger was stopped");
  } finally {
    service("up", "-d", "--no-deps", "--force-recreate", "ledger");
  }

  const deadline = Date.now() + 30_000;
  for (;;) {
    try {
      checkLedgerTls();
      break;
    } catch (error) {
      if (Date.now() >= deadline) throw error;
      await wait(600);
    }
  }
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
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
