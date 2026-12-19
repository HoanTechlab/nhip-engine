import { sendNotification } from "web-push";

const hosts = new Set(["fcm.googleapis.com", "updates.push.services.mozilla.com", "web.push.apple.com"]);
const title = "Mật Hội";
const body = "Bạn có thông báo mới. Mở hộp thư để xem.";

export function nativeMessage(job, seconds) {
  const tag = `mh-${job.id}`;
  const notification = { title, body };
  const silent = !job.sound;
  return {
    fid: job.subscription.fid,
    notification,
    data: { inbox: job.id },
    android: {
      ttl: seconds * 1000,
      collapseKey: "inbox",
      notification: {
        tag,
        channelId: `inbox_${Number(job.sound)}${Number(job.vibration)}`,
        defaultSound: !silent,
        defaultVibrateTimings: job.vibration,
      },
    },
    apns: {
      headers: {
        "apns-collapse-id": tag,
        "apns-expiration": String(Math.floor(Date.now() / 1000) + seconds),
      },
      payload: { aps: silent ? {} : { sound: "default" } },
    },
  };
}

// Không theo URL của người chơi. Chỉ giao cho nhà cung cấp đã biết, không ghi lại thông tin định tuyến.
export async function deliver(job, vapidDetails, native, web = sendNotification) {
  const ttl = Math.min(30, Math.floor((job.expires - Date.now()) / 1000));
  if (!(ttl > 0)) return "expired";
  try {
    if (job.platform === "web") {
      const url = new URL(job.subscription.endpoint);
      if (url.protocol !== "https:" || url.port || url.username || url.password || url.hash || !hosts.has(url.hostname))
        return "gone";
      const payload = JSON.stringify({ id: job.id, sound: job.sound, vibration: job.vibration });
      await web(job.subscription, payload, { TTL: ttl, timeout: 5000, vapidDetails });
    } else if ((job.platform === "android" || job.platform === "ios") && native) {
      await native.send(nativeMessage(job, ttl));
    } else return "disabled";
    return "sent";
  } catch (e) {
    if (e?.statusCode === 404 || e?.statusCode === 410 || e?.code === "messaging/registration-token-not-registered" ||
        e?.code === "messaging/registration-not-registered") return "gone";
    return "failed";
  }
}
