package uz.ovozli;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/** Gemini Live bilan uzluksiz ovozli suhbat: mikrofon -> Gemini -> karnay, buyruqlar funksiya orqali. */
class GeminiSession {

    enum End { ASLEEP, IDLE, CALL, MUSIC, ERROR }

    /** Hammasi asosiy oqimda chaqiriladi. */
    interface Host {
        void onReady();
        void onUserText(String s);
        void onJarvisText(String s);
        JSONObject onTool(String name, JSONObject args) throws JSONException;
        void onLook(ScreenEye.Got got);   // ekran rasmini so'raydi
        void onStranger();            // begona ovoz eshitildi, uzatilmadi
        void onQuiet();               // Jarvis gapirib bo'ldi
        void onEnd(End why, String message);
    }

    private static final String URL =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";
    /** Birinchisi ulanmasa, keyingisi sinaladi. */
    private static final String[] MODELS = {"gemini-4-live", "gemini-4-live", "gemini-4-live", "gemini-3.8-live", "gemini-3.1-flash-live-preview"};
    private static final boolean[] SEARCH = {true, false, false, false, false};
    private static final int IN_RATE = 16000, OUT_RATE = 24000, CHUNK = 1600; // 100 ms

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build();
    private static int variant = 0;   // ishlagan variant keyingi suhbat uchun eslab qolinadi

    static volatile float level = 0f;      // foydalanuvchi ovozi balandligi 0..1
    static volatile boolean speaking = false;
    static volatile String speed = "";    // oxirgi javob vaqti va model, ekranda ko'rsatiladi
    private volatile long lastVoiced = 0;

    private final Context ctx;
    private final Host host;
    private final String key, voice;
    private final long idleMs;             // 0 = cheklovsiz
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LinkedBlockingQueue<byte[]> play = new LinkedBlockingQueue<>();

    private volatile boolean alive = true;
    private volatile boolean ready = false;
    private volatile WebSocket ws;
    private volatile long playUntil = 0;
    private volatile long lastActive = SystemClock.elapsedRealtime();
    private volatile boolean sleepAfterSpeech = false;
    private volatile boolean quietSent = true;
    private String handle;                 // uzilsa, suhbatni davom ettirish uchun
    private boolean everReady = false;
    private int failures = 0;

    GeminiSession(Context c, String key, String voice, long idleMs, Host h) {
        ctx = c;
        this.key = key;
        this.voice = voice;
        this.idleMs = idleMs;
        host = h;
    }

    private android.content.SharedPreferences prefs() { return ctx.getSharedPreferences(Actions.PREFS, Context.MODE_PRIVATE); }

    private static long today() { return System.currentTimeMillis() / 86_400_000L; }

    void start() {
        // Bugun ishlagan variantdan boshlaymiz, ertasiga hammasi qaytadan sinaladi
        variant = prefs().getLong("variant_day", 0) == today() ? prefs().getInt("variant", 0) : 0;
        // Sekinroq zaxira modelda qolib ketmaslik uchun 10 daqiqadan keyin asosiy modelga qaytamiz
        if (variant > 1 && System.currentTimeMillis() - prefs().getLong("variant_at", 0) > 600_000) variant = 1;
        new Thread(this::micLoop, "gemini-mic").start();
        new Thread(this::playLoop, "gemini-play").start();
        connect();
    }

    void stop() { finish(null, null); }

    private void finish(End why, String msg) {
        ui.post(() -> {
            if (!alive) return;
            alive = false;
            level = 0f;
            speaking = false;
            WebSocket w = ws;
            ws = null;
            if (w != null) w.close(1000, null);
            if (why != null) host.onEnd(why, msg);
        });
    }

    // ===================== Ulanish =====================

    private void connect() {
        if (!alive) return;
        ready = false;
        ws = HTTP.newWebSocket(new Request.Builder().url(URL).header("x-goog-api-key", key).build(), new WebSocketListener() {
            @Override public void onOpen(WebSocket w, Response r) {
                try { w.send(new JSONObject().put("setup", setup()).toString()); }
                catch (Exception e) { finish(End.ERROR, "Sozlash xatosi: " + e.getMessage()); }
            }
            @Override public void onMessage(WebSocket w, String s) { handle(w, s); }
            @Override public void onMessage(WebSocket w, ByteString b) { handle(w, b.utf8()); }
            @Override public void onClosing(WebSocket w, int code, String reason) {
                w.close(1000, null);
                ui.post(() -> lost(w, code + " " + reason));
            }
            @Override public void onFailure(WebSocket w, Throwable t, Response r) {
                ui.post(() -> lost(w, r != null ? "HTTP " + r.code() : String.valueOf(t.getMessage())));
            }
        });
    }

    private void saveVariant() { prefs().edit().putInt("variant", variant).putLong("variant_day", today()).putLong("variant_at", System.currentTimeMillis()).apply(); }

    private JSONObject setup() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = ctx.getAssets().open("gemini_setup.json")) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        JSONObject s = new JSONObject(out.toString("UTF-8"));
        s.put("model", "models/" + MODELS[variant]);
        s.getJSONObject("generationConfig").getJSONObject("speechConfig").getJSONObject("voiceConfig")
                .getJSONObject("prebuiltVoiceConfig").put("voiceName", variant >= 2 && voice.equals("Koda") ? "Charon" : voice);
        if (!SEARCH[variant]) s.put("tools", new JSONArray().put(s.getJSONArray("tools").getJSONObject(0)));
        JSONObject sys = s.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0);
        sys.put("text", sys.getString("text") + " Telefonda o'rnatilgan ilovalar: " + Actions.appNames(ctx) + ".");
        if (handle != null) s.getJSONObject("sessionResumption").put("handle", handle);
        return s;
    }

    /** Ulanish uzildi: qayta ulanamiz yoki xatoni aytamiz. */
    private void lost(WebSocket w, String why) {
        if (!alive || w != ws) return;
        boolean wasReady = ready;
        ready = false;
        String low = why.toLowerCase();
        if (low.contains("api key") || low.contains("api_key") || low.contains("http 401") || low.contains("http 403")) {
            finish(End.ERROR, "Gemini kaliti noto'g'ri yoki ruxsati yo'q. Google javobi: " + why);
            return;
        }
        if (low.contains("quota") || low.contains("exhausted") || low.contains("http 429")) {
            // Limit har model va qidiruv uchun alohida: keyingi variantni sinaymiz
            if (variant < MODELS.length - 1) {
                variant++;
                handle = null;
                saveVariant();
                ui.postDelayed(this::connect, 300);
                return;
            }
            prefs().edit().remove("variant_day").apply();
            finish(End.ERROR, "Gemini bepul limiti tugadi. Google javobi: " + why);
            return;
        }
        if (low.contains("unable to resolve") || low.contains("failed to connect")) {
            finish(End.ERROR, "Internet yo'q.");
            return;
        }
        if (wasReady) failures = 0;
        else if (handle != null) handle = null;          // eski suhbat muddati o'tgan bo'lishi mumkin
        else if (!everReady && variant < MODELS.length - 1) { variant++; saveVariant(); }
        if (++failures > 8) { prefs().edit().remove("variant_day").apply(); finish(End.ERROR, "Gemini ulanmadi: " + why); return; }
        ui.postDelayed(this::connect, Math.min(1500L, 300L * failures));
    }

    // ===================== Kelgan xabarlar =====================

    private void handle(WebSocket w, String text) {
        if (!alive || w != ws) return;
        try {
            JSONObject m = new JSONObject(text);
            if (m.has("setupComplete")) {
                ready = true;
                everReady = true;
                ui.post(() -> { if (alive) host.onReady(); });
            }
            JSONObject c = m.optJSONObject("serverContent");
            if (c != null) content(c);
            JSONObject t = m.optJSONObject("toolCall");
            if (t != null) tools(w, t.getJSONArray("functionCalls"));
            JSONObject r = m.optJSONObject("sessionResumptionUpdate");
            if (r != null && r.optBoolean("resumable") && r.has("newHandle")) handle = r.getString("newHandle");
        } catch (JSONException ignored) { }
    }

    private void content(JSONObject c) throws JSONException {
        if (c.optBoolean("interrupted")) { play.clear(); playUntil = 0; }
        JSONObject turn = c.optJSONObject("modelTurn");
        JSONArray parts = turn == null ? null : turn.optJSONArray("parts");
        for (int i = 0; parts != null && i < parts.length(); i++) {
            JSONObject d = parts.getJSONObject(i).optJSONObject("inlineData");
            if (d == null || !d.optString("mimeType").startsWith("audio/")) continue;
            byte[] pcm = Base64.decode(d.getString("data"), Base64.DEFAULT);
            long now = SystemClock.elapsedRealtime();
            playUntil = Math.max(now + 150, playUntil) + pcm.length * 1000L / (OUT_RATE * 2);
            if (quietSent && lastVoiced > 0) {
                long ms = now - lastVoiced;
                speed = "Oxirgi javob: " + ms / 1000 + "." + ms % 1000 / 100 + " soniya, model: " + MODELS[variant];
            }
            quietSent = false;
            lastActive = playUntil;
            play.add(pcm);
        }
        JSONObject in = c.optJSONObject("inputTranscription"), out = c.optJSONObject("outputTranscription");
        if (in != null && !in.optString("text").isEmpty()) {
            lastActive = Math.max(lastActive, SystemClock.elapsedRealtime());
            String s = in.getString("text");
            ui.post(() -> { if (alive) host.onUserText(s); });
        }
        if (out != null && !out.optString("text").isEmpty()) {
            String s = out.getString("text");
            ui.post(() -> { if (alive) host.onJarvisText(s); });
        }
    }

    private void tools(WebSocket w, JSONArray calls) {
        lastActive = Math.max(lastActive, SystemClock.elapsedRealtime());
        ui.post(() -> {
            if (!alive) return;
            try {
                JSONArray res = new JSONArray();
                for (int i = 0; i < calls.length(); i++) {
                    JSONObject f = calls.getJSONObject(i);
                    String name = f.getString("name");
                    JSONObject args = f.optJSONObject("args"), r;
                    if (name.equals("look_at_screen")) { look(w, f.optString("id")); continue; }
                    if (name.equals("end_conversation")) {
                        sleepAfterSpeech = true;
                        r = new JSONObject().put("result", "ok");
                        ui.postDelayed(() -> finish(End.ASLEEP, null), 8000);
                    } else {
                        try { r = host.onTool(name, args == null ? new JSONObject() : args); }
                        catch (Exception e) { r = new JSONObject().put("error", String.valueOf(e.getMessage())); }
                    }
                    res.put(new JSONObject().put("id", f.optString("id")).put("name", name).put("response", r));
                }
                if (res.length() > 0) w.send(new JSONObject().put("toolResponse", new JSONObject().put("functionResponses", res)).toString());
            } catch (JSONException ignored) { }
        });
    }

    /** Avval rasm, keyin funksiya javobi ketadi, shunda Gemini javobni rasmga qarab tuzadi. */
    private void look(WebSocket w, String id) {
        host.onLook((jpeg, error) -> {
            if (!alive || w != ws) return;
            lastActive = Math.max(lastActive, SystemClock.elapsedRealtime());
            try {
                if (jpeg != null) w.send(new JSONObject().put("realtimeInput", new JSONObject().put("video", new JSONObject()
                        .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP)).put("mimeType", "image/jpeg"))).toString());
                String answer = new JSONObject().put("toolResponse", new JSONObject().put("functionResponses", new JSONArray().put(
                        new JSONObject().put("id", id).put("name", "look_at_screen").put("response", new JSONObject().put("result",
                                jpeg != null ? "Ekranning hozirgi rasmi yuborildi, shu rasmga qarab javob ber." : error))))).toString();
                ui.postDelayed(() -> { if (alive && w == ws) w.send(answer); }, jpeg != null ? 400 : 0);
            } catch (JSONException ignored) { }
        });
    }

    // ===================== Mikrofon =====================

    private void micLoop() {
        AudioManager am = ctx.getSystemService(AudioManager.class);
        AudioRecord rec = null;
        ArrayDeque<byte[]> early = new ArrayDeque<>();   // ulanguncha aytilgan gap yo'qolmasin
        short[] buf = new short[CHUNK];
        int musicTicks = 0, micFails = 0;
        Gain gain = new Gain(100);
        float[] owner = SpeakerId.owner(ctx);
        try {
            SpeakerId id = owner == null ? null : SpeakerId.get(ctx);
            VoiceGate gate = new VoiceGate(owner == null ? null : p -> id.score(owner, p));
            boolean wasDenied = false;
            while (alive) {
                if (am.getMode() != AudioManager.MODE_NORMAL) { finish(End.CALL, null); return; }
                if (rec == null) {
                    int min = AudioRecord.getMinBufferSize(IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                    rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, IN_RATE,
                            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, IN_RATE * 4));
                    if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                        rec.release();
                        rec = null;
                        if (++micFails > 10) { finish(End.ERROR, "Mikrofon band."); return; }
                        Thread.sleep(300);
                        continue;
                    }
                    rec.startRecording();
                }
                int got = 0;
                while (got < CHUNK && alive) {
                    int n = rec.read(buf, got, CHUNK - got);
                    if (n <= 0) break;
                    got += n;
                }
                if (got < CHUNK) {
                    rec.release();
                    rec = null;
                    if (++micFails > 10) { finish(End.ERROR, "Mikrofon ishlamadi."); return; }
                    Thread.sleep(300);
                    continue;
                }
                micFails = 0;

                long now = SystemClock.elapsedRealtime();
                boolean own = now < playUntil + 400;     // o'z ovozini eshitib qolmasin
                speaking = now < playUntil;
                if (!own && !quietSent) {
                    quietSent = true;
                    ui.post(() -> { if (alive) host.onQuiet(); });
                    if (sleepAfterSpeech) { finish(End.ASLEEP, null); return; }
                }
                // Boshqa ilovada musiqa yoki video boshlansa, uni Gemini'ga uzatmaymiz
                musicTicks = !own && am.isMusicActive() ? musicTicks + 1 : 0;
                if (musicTicks > 30) { finish(End.MUSIC, null); return; }
                if (idleMs > 0 && now - lastActive > idleMs) { finish(End.IDLE, null); return; }

                if (own) java.util.Arrays.fill(buf, (short) 0);
                short[] loud = own ? buf.clone() : gain.apply(buf);
                level = Math.min(1f, VoiceGate.rms(loud) / 5000f);
                List<short[]> send = own ? Collections.singletonList(loud) : gate.feed(buf, loud);
                if (!own && gate.talking) lastVoiced = now;
                if (gate.denied != wasDenied) {
                    wasDenied = gate.denied;
                    if (wasDenied) ui.post(() -> { if (alive) host.onStranger(); });
                }
                for (short[] c : send) early.add(bytes(c));
                while (early.size() > 100) early.poll();

                WebSocket w = ws;
                if (!ready || w == null) continue;
                while (!early.isEmpty()) sendAudio(w, early.poll());
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            finish(End.ERROR, "Mikrofon xatosi: " + e.getMessage());
        } finally {
            if (rec != null) rec.release();
        }
    }

    private static byte[] bytes(short[] a) {
        byte[] b = new byte[a.length * 2];
        for (int i = 0; i < a.length; i++) { b[2 * i] = (byte) a[i]; b[2 * i + 1] = (byte) (a[i] >> 8); }
        return b;
    }

    private void sendAudio(WebSocket w, byte[] pcm) throws JSONException {
        if (w.queueSize() > 500_000) return;   // internet juda sekin
        w.send(new JSONObject().put("realtimeInput", new JSONObject().put("audio", new JSONObject()
                .put("data", Base64.encodeToString(pcm, Base64.NO_WRAP))
                .put("mimeType", "audio/pcm;rate=16000"))).toString());
    }

    // ===================== Karnay =====================

    private void playLoop() {
        int min = AudioTrack.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(OUT_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, OUT_RATE / 2)).build();
        boolean on = false;
        try {
            while (alive) {
                byte[] b = play.poll(200, TimeUnit.MILLISECONDS);
                if (b == null) {
                    if (on && SystemClock.elapsedRealtime() > playUntil + 300) { t.pause(); t.flush(); on = false; }
                    continue;
                }
                if (!on) { t.play(); on = true; }
                for (int off = 0; off < b.length && alive; ) {
                    int n = t.write(b, off, Math.min(4800, b.length - off));
                    if (n <= 0) break;
                    off += n;
                }
            }
        } catch (InterruptedException ignored) {
        } finally {
            t.release();
        }
    }
}
