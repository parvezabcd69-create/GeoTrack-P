const { after, before, test } = require("node:test");
const assert = require("node:assert/strict");
const { createMockUserToken } = require("@firebase/util");
const { readFileSync } = require("node:fs");
const { assertSucceeds, assertFails, initializeTestEnvironment } = require("@firebase/rules-unit-testing");

let env;
before(async () => {
  env = await initializeTestEnvironment({
    projectId: "demo-geotrack-p",
    database: { rules: readFileSync("database.rules.json", "utf8") },
    firestore: { rules: readFileSync("firestore.rules", "utf8") },
  });
});
after(async () => { await env?.cleanup(); });

async function database(user, method, path, data, expected = 200) {
  const host = process.env.FIREBASE_DATABASE_EMULATOR_HOST;
  assert.match(host || "", /^(127\.0\.0\.1|localhost):[0-9]+$/);
  const url = new URL(`http://${host}/${path}.json?ns=demo-geotrack-p`);
  if (user) {
    url.searchParams.set("auth", createMockUserToken({ sub: user }, "demo-geotrack-p"));
  }
  const result = await fetch(url, {
    method,
    headers: { "Content-Type": "application/json" },
    body: data === undefined ? undefined : JSON.stringify(data),
    signal: AbortSignal.timeout(10000),
  });
  const response = await result.text();
  assert.equal(result.status, expected, `${method} ${path}: ${response}`);
}

test("live sharing needs both parties, isolates viewers and honors revocation", async () => {
  const path = "shares/sharer/alice";
  const until = Date.now() + 60000;
  const point = { lat: 23.8, lng: 90.4, at: { ".sv": "timestamp" } };

  await database("sharer", "PUT", path, { until }, 401);
  await database("sharer", "PUT", "consent/alice/sharer", until, 401);
  await database("alice", "PUT", "consent/alice/sharer", until + 60000);
  await database("bob", "PUT", "consent/bob/sharer", until + 60000);
  await database("alice", "GET", path, undefined, 401);
  await database("sharer", "PUT", path, { until });
  await database("sharer", "PUT", "shares/sharer/bob", { until });
  await database("sharer", "PUT", path + "/point", { ...point, lat: 95 }, 401);
  await database("sharer", "PUT", path + "/point", point);
  await database("sharer", "PUT", path + "/sos", { ".sv": "timestamp" });
  await database("alice", "GET", path);
  await database("bob", "GET", "shares/sharer/bob");
  await database("bob", "GET", path, undefined, 401);
  await database("outsider", "GET", path, undefined, 401);
  await database(null, "GET", path, undefined, 401);
  await database("alice", "GET", "shares/sharer", undefined, 401);
  await database("alice", "PUT", path + "/point", point, 401);

  await database("alice", "DELETE", "consent/alice/sharer");
  await database("alice", "GET", path, undefined, 401);
  await database("sharer", "PUT", path + "/point", point, 401);
  await database("sharer", "DELETE", path);
  await database("sharer", "DELETE", "shares/sharer/bob");
  await database("bob", "GET", "shares/sharer/bob", undefined, 401);
});

test("profiles validate every write and remain private", async () => {
  const owner = env.authenticatedContext("owner").firestore();
  const other = env.authenticatedContext("other").firestore();
  const guest = env.unauthenticatedContext().firestore();
  // The rules testing compat client exposes the server timestamp via firebase/compat.
  const firebase = require("firebase/compat/app").default;
  require("firebase/compat/firestore");
  const update = () => firebase.firestore.FieldValue.serverTimestamp();
  const profile = owner.doc("profiles/owner");
  await assertSucceeds(profile.set({ name: "Owner", updatedAt: update() }));
  await assertSucceeds(profile.get());
  await assertFails(other.doc("profiles/owner").get());
  await assertFails(guest.collection("profiles").get());
  await assertFails(other.doc("profiles/owner").update({ name: "Other", updatedAt: update() }));
  await assertFails(profile.update({ name: "a".repeat(81), updatedAt: update() }));
  await assertFails(profile.update({ photo: "untrusted URL", updatedAt: update() }));
  await assertFails(profile.update({ isAdmin: true, updatedAt: update() }));
  await assertFails(profile.set({ name: "Missing timestamp" }));
  await assertSucceeds(profile.delete());
});
