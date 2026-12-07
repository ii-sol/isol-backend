const assert = require("node:assert/strict");
const { execFileSync } = require("node:child_process");
const { randomInt } = require("node:crypto");
const { realpathSync } = require("node:fs");
const { setTimeout: wait } = require("node:timers/promises");

const origin = new URL(process.env.ISOL_E2E_BASE_URL ?? "http://127.0.0.1:41810");
const project = process.env.ISOL_E2E_PROJECT ?? "isol-e2e-money";
const context = process.env.ISOL_E2E_DOCKER_CONTEXT ?? "colima-isol";
const composeFiles = (process.env.ISOL_E2E_COMPOSE_FILES ?? "compose.yaml").split(",");

assert.equal(process.env.ISOL_E2E_ISOLATED, "1", "Run against a disposable deployment.");
assert.equal(origin.protocol, "http:");
assert.equal(origin.hostname, "127.0.0.1");
assert.equal(origin.href, origin.origin + "/");
assert.ok(origin.port && origin.port !== "41800", "Do not use the production port.");
assert.match(project, /^isol-e2e-[a-z0-9-]+$/);
assert.ok(process.env.ISOL_E2E_RUNTIME, "Set ISOL_E2E_RUNTIME to the disposable deployment directory.");
const runtime = realpathSync(process.env.ISOL_E2E_RUNTIME);

function docker(...args) {
  return execFileSync("docker", ["--context", context, ...args], {
    cwd: runtime,
    encoding: "utf8",
    timeout: 45_000,
    env: { ...process.env, ISOL_WEB_PORT: origin.port },
  }).trim();
}

function compose(overrides = []) {
  const files = [...composeFiles, ...overrides].flatMap((file) => ["-f", file]);
  return (...args) => docker("compose", "-p", project, ...files, ...args);
}

const service = compose();

function container(role) {
  const id = service("ps", "--quiet", role);
  assert.ok(id, `${role} container must be running`);
  return id;
}

function instance(role) {
  return docker("inspect", "--format", "{{.Id}} {{.State.StartedAt}}", container(role));
}

function networks(role) {
  return Object.keys(JSON.parse(docker("inspect", "--format", "{{json .NetworkSettings.Networks}}", container(role))));
}

function mounts(role) {
  return JSON.parse(docker("inspect", "--format", "{{json .Mounts}}", container(role)));
}

function assertDisposable() {
  assert.equal(service("port", "web", "80"), `127.0.0.1:${origin.port}`);
  for (const [role, path] of [["mysql", "/var/lib/mysql"], ["mongo", "/data/db"]]) {
    const mount = mounts(role).find(({ Destination }) => Destination === path);
    assert.equal(mount?.Type, "volume", `${role} data must use a disposable named volume`);
    const owner = docker("volume", "inspect", "--format", '{{index .Labels "com.docker.compose.project"}}', mount.Name);
    assert.equal(owner, project, `${role} volume must belong to the requested test project`);
  }
}

async function request(role, path, { data, token, key, status = 200, method = data === undefined ? "GET" : "POST" } = {}) {
  const response = await fetch(new URL(`/api/${role}${path}`, origin), {
    method,
    headers: {
      ...(data !== undefined && { "Content-Type": "application/json" }),
      ...(token && { Authorization: token }),
      ...(key && { "Idempotency-Key": key }),
    },
    body: data === undefined ? undefined : JSON.stringify(data),
    signal: AbortSignal.timeout(7_000),
  });
  const expected = Array.isArray(status) ? status : [status];
  assert.ok(expected.includes(response.status), `${role} ${method} ${path} returned ${response.status}; expected ${expected.join(" or ")}`);
  const result = await response.json().catch(() => {
    throw new Error(`${role} ${method} ${path} returned no JSON envelope`);
  });
  assert.equal(result.success, response.ok, `${role} ${method} ${path} envelope`);
  return { account: result.response, token: response.headers.get("authorization") };
}

function signIn(role, credentials) {
  return request(role, "/auth/login", { data: credentials });
}

async function enroll(role, name, status = 200) {
  let phoneNum;
  for (let attempt = 0; attempt < 40; attempt++) {
    const candidate = `010-0083-${String(randomInt(10_000)).padStart(4, "0")}`;
    const check = await request(role, "/auth/useful-phone", { data: { phoneNum: candidate }, status: [200, 409] });
    if (check.account) {
      phoneNum = candidate;
      break;
    }
  }
  assert.ok(phoneNum, "No unused phone number remained in the test range.");
  const credentials = { phoneNum, accountInfo: "618967" };
  const signup = await request(role, "/auth/join", { data: { ...credentials, name, birthDate: "2012-02-29", profileId: 1 }, status });
  if (status === 202) assert.match(signup.account, /로그인/);
  return credentials;
}

async function linkedFamily(childName, parentName) {
  const [child, parent] = await Promise.all([enroll("child", childName), enroll("parent", parentName)]);
  const childLogin = await signIn("child", child);
  await request("child", "/users", { token: childLogin.token, data: { phoneNum: parent.phoneNum, parentsAlias: "보호자" } });
  const parentLogin = await signIn("parent", parent);
  assert.ok(childLogin.token && parentLogin.token);
  return { child, parent, childLogin, parentLogin };
}

async function waitUntilReady(check, timeout = 30_000) {
  const deadline = Date.now() + timeout;
  for (;;) {
    try {
      return await check();
    } catch (error) {
      if (Date.now() >= deadline) throw error;
      await wait(600);
    }
  }
}

function monthQuery() {
  const [year, month] = new Date().toLocaleDateString("sv-SE", { timeZone: "Asia/Seoul" }).split("-");
  return `year=${year}&month=${month}`;
}

module.exports = {
  assertDisposable, compose, enroll, instance, linkedFamily, monthQuery, mounts, networks,
  request, runtime, service, signIn, waitUntilReady,
};
