import { test } from "node:test";
import assert from "node:assert/strict";
import { generateRequestDetails, generateVAPIDKeys } from "web-push";
import { randomBytes } from "node:crypto";
import { deliver } from "./delivery.mjs";

function job() {
  return {
    id: "42",
    expires: Date.now() + 60000,
    sound: false,
    vibration: false,
    platform: "web",
    subscription: {
      endpoint: "https://fcm.googleapis.com/fake",
      keys: { p256dh: generateVAPIDKeys().publicKey, auth: randomBytes(16).toString("base64url") },
    },
  };
}

test("Web Push tạo yêu cầu mã hóa thật nhưng không gửi ra mạng", async () => {
  const vapid = { ...generateVAPIDKeys(), subject: "https://example.org" };
  let request;
  const status = await deliver(job(), vapid, undefined, (subscription, payload, options) => {
    request = generateRequestDetails(subscription, payload, options);
    assert.deepEqual(JSON.parse(payload), { id: "42", sound: false, vibration: false });
  });
  assert.equal(status, "sent");
  assert.equal(request.headers["Content-Encoding"], "aes128gcm");
  assert.equal(request.headers.TTL, 30);
  assert.equal(request.body.includes('"id":"42"'), false);
});

test("bỏ tin cũ, từ chối địa chỉ lạ và gỡ đăng ký hết hạn", async () => {
  const input = job();
  const gone = () => { throw { statusCode: 410 }; };
  assert.equal(await deliver({ ...input, expires: 0 }, {}, undefined, gone), "expired");
  assert.equal(await deliver(input, {}, undefined, gone), "gone");
  input.subscription.endpoint = "https://example.org/no";
  assert.equal(await deliver(input, {}, undefined, () => 0), "gone");
});

test("Firebase nhận FID, hạn ngắn và thông điệp chung cho Android và iOS", async () => {
  const { getMessaging } = await import("firebase-admin/messaging");
  assert.equal(typeof getMessaging, "function");
  for (const platform of ["android", "ios"]) {
    let request;
    const fcm = { send(message) { request = message; } };
    const fid = "a".repeat(22);
    assert.equal(await deliver({ ...job(), platform, subscription: { fid } }, {}, fcm), "sent");
    assert.equal(request.fid, fid);
    assert.equal(request.android.ttl, 30000);
    assert.equal(request.android.notification.channelId, "inbox_00");
    assert.equal(request.apns.payload.aps.sound, undefined);
    assert.deepEqual(request.data, { inbox: "42" });
  }
});
