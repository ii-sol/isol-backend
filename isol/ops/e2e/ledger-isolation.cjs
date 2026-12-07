const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const {
  assertDisposable, enroll, instance, linkedFamily, monthQuery, networks, request, service, signIn, waitUntilReady,
} = require("./isolation-support.cjs");

const checkMarket = process.env.ISOL_E2E_CHECK_MARKET === "1";
const checkLedgerReads = process.env.ISOL_E2E_CHECK_LEDGER_READS === "1";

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
  if (checkLedgerReads) {
    const balanceStatus = service("exec", "-T", "child", "curl", "-s", "-o", "/dev/null", "-w", "%{http_code}",
      "--max-time", "4", "--cacert", ca, "https://ledger:8083/internal/account/v1/balances?owner=10000&status=1");
    assert.equal(balanceStatus, "401");
  }
}

async function main() {
  assertDisposable();
  checkLedgerTls();
  const { child, parent, childLogin, parentLogin } = await linkedFamily("원장자녀", "원장보호자");
  const childAccount = await request("child", "/account/1", { token: childLogin.token });
  assert.equal(childAccount.account.balance, 0);
  assert.equal((await request("parent", "/account/3", { token: parentLogin.token })).account.balance, 5_000_000);
  const roles = ["child", "parent", "web"];
  const instances = roles.map(instance);
  const oldLedger = instance("ledger");
  const transfer = { token: parentLogin.token, key: randomUUID(),
    data: { receiverAccountNum: childAccount.account.accountNum, sendStatus: 3, amountWon: 4242 } };
  const historyPath = `/account/history?${monthQuery()}&status=3`;
  const seedAmount = checkLedgerReads ? 137 : 0;
  let priorReceipt;
  if (checkLedgerReads) {
    priorReceipt = (await request("parent", "/v2/transfers", {
      ...transfer, data: { ...transfer.data, amountWon: seedAmount }, key: randomUUID(), status: 201,
    })).account;
    assert.equal(priorReceipt.amountWon, seedAmount);
    assert.equal((await request("parent", `/v2/transfers/${priorReceipt.id}`, { token: parentLogin.token })).account.id, priorReceipt.id);
    await request("child", `/v2/transfers/${priorReceipt.id}`, { token: childLogin.token, status: 404 });
  }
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
    if (checkLedgerReads) {
      const childUnavailable = { token: childOffline.token, status: 503 };
      const parentUnavailable = { token: parentOffline.token, status: 503 };
      await Promise.all([
        request("child", "/account/1", childUnavailable),
        request("parent", "/account/3", parentUnavailable),
        request("parent", historyPath, parentUnavailable),
        request("parent", `/account/find/${childLogin.account.sn}`, parentUnavailable),
        request("parent", `/account/find/history?csn=${childLogin.account.sn}&${monthQuery()}&status=1`, parentUnavailable),
        request("parent", `/v2/transfers/${priorReceipt.id}`, parentUnavailable),
      ]);
    } else {
      assert.equal((await request("child", "/account/1", { token: childOffline.token })).account.balance, 0);
      assert.equal((await request("parent", "/account/3", { token: parentOffline.token })).account.balance, 5_000_000);
    }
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
  const childBalance = seedAmount + 4242;
  const parentBalance = 5_000_000 - childBalance;
  assert.equal((await request("child", "/account/1", { token: childLogin.token })).account.balance, childBalance);
  assert.equal((await request("parent", "/account/3", { token: parentLogin.token })).account.balance, parentBalance);
  if (checkLedgerReads) {
    const restoredHistory = await request("parent", historyPath, { token: parentLogin.token });
    const restoredReceipt = await request("parent", `/v2/transfers/${priorReceipt.id}`, { token: parentLogin.token });
    assert.deepEqual(restoredReceipt.account, priorReceipt);
    assert.equal(restoredHistory.account.filter((row) => row.amount === seedAmount && row.direction === "DEBIT").length, 1);
    console.log("PASS ledger read outage was scoped to accounts and prior history and receipts recovered");
  }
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
  const history = await request("parent", historyPath, { token: parentRestored.token });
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
      assert.equal((await request("child", "/account/1", { token: childOffline.token })).account.balance, childBalance);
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
