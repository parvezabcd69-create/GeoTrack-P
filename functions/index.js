const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { getMessaging } = require("firebase-admin/messaging");
const { onValueWritten } = require("firebase-functions/v2/database");
const { defineString } = require("firebase-functions/params");
const { createHash } = require("node:crypto");

initializeApp();
const instance = defineString("GEOTRACK_DATABASE_INSTANCE");
const region = defineString("GEOTRACK_DATABASE_FUNCTION_REGION");

exports.sendSos = onValueWritten({
  ref: "/shares/{owner}/{recipient}/sos",
  region,
}, async (event) => {
  if (event.instance !== instance.value()) return;
  const { owner, recipient } = event.params;
  const at = event.data.after.val();
  const now = Date.now();
  if (!Number.isSafeInteger(at) || at > now || now - at > 60_000) return;
  const share = event.data.after.ref.parent;
  const root = share.root;
  const [current, consent] = await Promise.all([
    share.get(),
    root.child("consent").child(recipient).child(owner).get(),
  ]);
  if (current.child("sos").val() !== at || current.child("until").val() <= now || consent.val() <= now) return;

  const firestore = getFirestore();
  const key = createHash("sha256").update(JSON.stringify([owner, recipient])).digest("hex");
  const throttle = firestore.collection("sosThrottle").doc(key);
  const send = await firestore.runTransaction(async (transaction) => {
    const state = await transaction.get(throttle);
    if (state.exists && state.get("at") >= at - 60_000) return false;
    transaction.set(throttle, { at });
    return true;
  });
  if (!send) return;

  const devices = await firestore.collection("devices").doc(recipient).collection("tokens")
    .orderBy("updatedAt", "desc").limit(20).get();
  const tokens = [...new Set(devices.docs.map((device) => device.get("token")))];
  if (!tokens.length) return;
  await getMessaging().sendEachForMulticast({
    tokens,
    data: { type: "sos", owner, recipient, at: String(at) },
    android: { priority: "high", ttl: 60_000 },
  });
});
