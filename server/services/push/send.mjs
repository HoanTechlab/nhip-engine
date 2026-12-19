import { readFileSync, writeFileSync } from "node:fs";
import { randomBytes } from "node:crypto";
import { generateVAPIDKeys } from "web-push";
import { deliver } from "./delivery.mjs";

async function run() {
  if (process.argv[2] === "init") {
    const site = new URL(process.argv[3]);
    if (site.protocol !== "https:" || site.origin !== process.argv[3]) throw new Error();
    const config = { ...generateVAPIDKeys(), subject: site.origin, storageKey: randomBytes(32).toString("base64url") };
    writeFileSync(process.argv[4], JSON.stringify(config), { mode: 0o600, flag: "wx" });
    return;
  }
  const { batch } = JSON.parse(readFileSync(0, "utf8"));
  if (!Array.isArray(batch) || batch.length > 16) throw new Error();
  const { subject, publicKey, privateKey } = JSON.parse(readFileSync(process.env.BZN_ID_PUSH_FILE, "utf8"));
  let native;
  if (batch.some((job) => job.platform !== "web") && process.env.BZN_ID_FIREBASE_FILE) {
    const { cert, initializeApp } = await import("firebase-admin/app");
    const { getMessaging } = await import("firebase-admin/messaging");
    native = getMessaging(initializeApp({ credential: cert(process.env.BZN_ID_FIREBASE_FILE) }));
  }
  const results = await Promise.all(batch.map(async (job) => [
    job.id, await deliver(job, { subject, publicKey, privateKey }, native)
  ]));
  process.stdout.write(JSON.stringify(Object.fromEntries(results)));
}
run().catch(() => {
  process.exitCode = 1;
});
