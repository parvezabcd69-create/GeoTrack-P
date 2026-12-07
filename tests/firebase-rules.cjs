const { after, before, test } = require("node:test");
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

test("live sharing needs both parties, isolates viewers and honors revocation", async () => {
  const sharer = env.authenticatedContext("sharer").database();
  const alice = env.authenticatedContext("alice").database();
  const bob = env.authenticatedContext("bob").database();
  const outsider = env.authenticatedContext("outsider").database();
  const guest = env.unauthenticatedContext().database();
  const path = "shares/sharer/alice";
  const until = Date.now() + 60000;
  const point = { lat: 23.8, lng: 90.4, at: { ".sv": "timestamp" } };

  await assertFails(sharer.ref(path).set({ until }));
  await assertFails(sharer.ref("consent/alice/sharer").set(until));
  await assertSucceeds(alice.ref("consent/alice/sharer").set(until + 60000));
  await assertSucceeds(bob.ref("consent/bob/sharer").set(until + 60000));
  await assertFails(alice.ref(path).get());
  await assertSucceeds(sharer.ref(path).set({ until }));
  await assertSucceeds(sharer.ref("shares/sharer/bob").set({ until }));
  await assertFails(sharer.ref(path + "/point").set({ ...point, lat: 95 }));
  await assertSucceeds(sharer.ref(path + "/point").set(point));
  await assertSucceeds(sharer.ref(path + "/sos").set({ ".sv": "timestamp" }));
  await assertSucceeds(alice.ref(path).get());
  await assertSucceeds(bob.ref("shares/sharer/bob").get());
  await assertFails(bob.ref(path).get());
  await assertFails(outsider.ref(path).get());
  await assertFails(guest.ref(path).get());
  await assertFails(alice.ref("shares/sharer").get());
  await assertFails(alice.ref(path + "/point").set(point));

  await assertSucceeds(alice.ref("consent/alice/sharer").remove());
  await assertFails(alice.ref(path).get());
  await assertFails(sharer.ref(path + "/point").set(point));
  await assertSucceeds(sharer.ref(path).remove());
  await assertSucceeds(sharer.ref("shares/sharer/bob").remove());
  await assertFails(bob.ref("shares/sharer/bob").get());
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
