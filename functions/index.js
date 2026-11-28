// يرسل إشعارًا لكل المستخدمين عند إضافة مستند جديد في notifications
// (يتطلب خطة Blaze في Firebase)
const { onDocumentCreated } = require("firebase-functions/v2/firestore");
const admin = require("firebase-admin");
admin.initializeApp();

exports.pushNewContent = onDocumentCreated("notifications/{id}", async (event) => {
  const d = event.data.data();
  const msg = {
    topic: "all",
    notification: {
      title: d.name || "Filmko",
      body: d.body || "وصلت إضافة جديدة إلى Filmko",
    },
    data: { titleId: d.titleId || "" },
    android: {
      notification: { channelId: "filmko", ...(d.poster ? { imageUrl: d.poster } : {}) },
    },
  };
  if (d.poster) msg.notification.imageUrl = d.poster;
  await admin.messaging().send(msg);
});
