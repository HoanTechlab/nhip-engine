// Không lưu nội dung riêng tư hoặc chặn yêu cầu của trang.
self.addEventListener("push", (event) => {
  const message = event.data?.json();
  if (typeof message?.id !== "string" || !/^[1-9][0-9]{0,18}$/.test(message.id)) return;
  const options = {
    body: "Bạn có thông báo mới. Mở hộp thư để xem.",
    tag: `mh-${message.id}`,
    renotify: false,
    silent: !message.sound,
  };
  if (message.sound) options.vibrate = message.vibration ? [70, 60, 90] : [];
  event.waitUntil(self.registration.showNotification("Mật Hội", options));
});
self.addEventListener("notificationclick", (event) => {
  event.notification.close();
  event.waitUntil(self.clients.openWindow("/?inbox"));
});
