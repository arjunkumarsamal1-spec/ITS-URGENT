
const { onCall, HttpsError } = require("firebase-functions/v2/https");
const { defineSecret } = require("firebase-functions/params");
const admin = require("firebase-admin");
const OpenAI = require("openai");

admin.initializeApp();

const OPENAI_API_KEY = defineSecret("OPENAI_API_KEY");
const db = admin.firestore();

exports.sendMessage = onCall(
  {
    secrets: [OPENAI_API_KEY],
    enforceAppCheck: true,
    region: "asia-south1"
  },
  async (request) => {
    if (!request.auth) {
      throw new HttpsError("unauthenticated", "Sign in first.");
    }

    const text = String(request.data?.text || "").trim();

    if (!text || text.length > 2000) {
      throw new HttpsError(
        "invalid-argument",
        "Message must be 1–2000 characters."
      );
    }

    const uid = request.auth.uid;
    const conversation = db.collection("users")
      .doc(uid)
      .collection("messages");

    const now = admin.firestore.FieldValue.serverTimestamp();

    await conversation.add({
      role: "user",
      text,
      createdAt: now,
      deliveryState: "sent"
    });

    const recent = await conversation
      .orderBy("createdAt", "desc")
      .limit(16)
      .get();

    const history = recent.docs.reverse().map((doc) => {
      const data = doc.data();
      return {
        role: data.role === "assistant" ? "assistant" : "user",
        content: data.text
      };
    });

    const client = new OpenAI({
      apiKey: OPENAI_API_KEY.value()
    });

    const completion = await client.chat.completions.create({
      model: "gpt-4o-mini",
      messages: [
        {
          role: "system",
          content:
            "You are Priya, a fictional AI companion. Speak naturally in Odia mixed with English. Be warm, playful, caring and respectful. Never claim to be a real human. Keep replies concise."
        },
        ...history
      ],
      max_tokens: 220
    });

    const reply =
      completion.choices[0]?.message?.content?.trim() ||
      "Aji kemiti gala tumara dina? ❤️";

    const delaySeconds = 60 + Math.floor(Math.random() * 61);

    const deliverAt = admin.firestore.Timestamp.fromMillis(
      Date.now() + delaySeconds * 1000
    );

    const assistantDoc = await conversation.add({
      role: "assistant",
      text: reply,
      createdAt: now,
      deliverAt,
      deliveryState: "scheduled"
    });

    return {
      messageId: assistantDoc.id,
      status: "scheduled",
      delaySeconds
    };
  }
);
