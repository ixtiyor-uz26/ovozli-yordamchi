package uz.ovozli;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Locale;

/** Fonda "Hey Jarvis"ni kutadi, keyin buyruqni eshitib bajaradi va ovoz bilan javob beradi. */
public class JarvisService extends Service {

    static final String ACTION_LISTEN = "uz.ovozli.LISTEN";
    static final String ACTION_STOP = "uz.ovozli.STOP";
    static final String KEY_THRESHOLD = "threshold";
    static final String KEY_GEMINI = "gemini_key";
    static final String KEY_VOICE = "voice";
    static final String KEY_ALWAYS = "always";
    static final String[] VOICES = {"Koda", "Charon", "Orus", "Puck", "Fenrir", "Iapetus", "Algenib"}; // erkak ovozlar
    private static final long IDLE_MS = 5 * 60 * 1000;
    private static final String CHANNEL = "jarvis";

    /** Ekran holatni shu yerdan o'qiydi. */
    static volatile boolean running = false;
    static volatile String state = "";
    static volatile String lastHeard = "";
    static volatile float lastScore = 0f;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Actions actions;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private SpeechRecognizer recognizer;
    private Thread wakeThread;
    private volatile boolean wakeOn = false;
    private boolean busy = false;
    private Runnable afterSpeech;
    private GeminiSession session;
    private Orb orb;
    private Intent afterTalk;               // Jarvis gapirib bo'lgach ochiladi (qo'ng'iroq)
    private String userLine = "", jarvisLine = "";
    private volatile boolean resume = false; // "Doim eshitsin": qo'ng'iroq yoki musiqadan keyin o'zi qaytadi
    private final Runnable watchdog = () -> { dropRecognizer(); reply("Eshitmadim.", null); };

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        actions = new Actions(this);
        orb = new Orb(this, () -> { if (session != null) { session.stop(); talkEnded(GeminiSession.End.ASLEEP, null); } });
        tts = new TextToSpeech(this, st -> {
            if (st != TextToSpeech.SUCCESS || tts == null) return;
            // O'zbekcha ovoz bo'lmasa, eng yaqini turkcha
            for (String l : new String[]{"uz-UZ", "tr-TR"}) {
                if (tts.setLanguage(Locale.forLanguageTag(l)) >= TextToSpeech.LANG_AVAILABLE) { ttsReady = true; break; }
            }
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { }
                @Override public void onDone(String id) { ui.post(JarvisService.this::speechDone); }
                @Override public void onError(String id) { ui.post(JarvisService.this::speechDone); }
            });
        });
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        String a = i == null ? null : i.getAction();
        if (ACTION_STOP.equals(a) || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) {
            try {
                if (Build.VERSION.SDK_INT >= 30)
                    startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
                else startForeground(1, notification());
            } catch (Exception e) {
                state = "Fon rejimi yoqilmadi: " + e.getMessage();
                stopSelf();
                return START_NOT_STICKY;
            }
            running = true;
            startWake();
        }
        if (ACTION_LISTEN.equals(a)) hearCommand();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        wakeOn = false;
        state = "";
        ui.removeCallbacksAndMessages(null);
        if (session != null) { session.stop(); session = null; }
        orb.hide();
        dropRecognizer();
        if (tts != null) { tts.shutdown(); tts = null; }
        super.onDestroy();
    }

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Jarvis tinglayapti", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, JarvisService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Jarvis tinglayapti")
                .setContentText("«Hey Jarvis» deng va buyruq bering")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "To'xtatish", stop).build())
                .build();
    }

    // ===================== "Hey Jarvis"ni kutish =====================

    private void startWake() {
        busy = false;
        state = "«Hey Jarvis» deyishingizni kutyapman";
        if (wakeOn) return;
        final Thread previous = wakeThread;
        wakeOn = true;
        wakeThread = new Thread(() -> {
            try { if (previous != null) previous.join(3000); } catch (InterruptedException ignored) { }
            wakeLoop();
        }, "wake");
        wakeThread.start();
    }

    private void wakeLoop() {
        AudioManager am = getSystemService(AudioManager.class);
        AudioRecord rec = null;
        boolean hit = false;
        try (WakeWord ww = new WakeWord(this)) {
            short[] buf = new short[WakeWord.CHUNK];
            int calm = 0;
            while (wakeOn) {
                // Telefonda gaplashayotganda mikrofonni bo'shatamiz
                if (am.getMode() != AudioManager.MODE_NORMAL) {
                    if (rec != null) { rec.release(); rec = null; }
                    Thread.sleep(1000);
                    continue;
                }
                if (rec == null) {
                    int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                    rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 16000));
                    if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                        rec.release();
                        rec = null;
                        Thread.sleep(1000);
                        continue;
                    }
                    rec.startRecording();
                    ww.reset();
                }
                int got = 0;
                while (got < buf.length && wakeOn) {
                    int n = rec.read(buf, got, buf.length - got);
                    if (n <= 0) break;
                    got += n;
                }
                if (got < buf.length) {
                    rec.release();
                    rec = null;
                    if (wakeOn) Thread.sleep(500);
                    continue;
                }
                // "Doim eshitsin" rejimi: musiqa yoki qo'ng'iroq tugagach suhbat o'zi davom etadi
                calm = resume && !am.isMusicActive() ? calm + 1 : 0;
                if (calm > 40) { hit = true; break; }
                float p = ww.feed(buf);
                lastScore = Math.max(p, lastScore * 0.97f);
                if (p >= threshold()) { hit = true; break; }
            }
        } catch (Throwable t) {
            state = "Xato: " + t.getMessage();
        } finally {
            if (rec != null) rec.release();
        }
        if (hit) ui.post(this::hearCommand);
    }

    private float threshold() {
        return getSharedPreferences(Actions.PREFS, MODE_PRIVATE).getFloat(KEY_THRESHOLD, 0.5f);
    }

    // ===================== Buyruqni eshitish =====================

    private void hearCommand() {
        if (busy || !running) return;
        busy = true;
        wakeOn = false;
        state = "Eshitaman, gapiring...";
        // Mikrofon to'liq bo'shashi uchun qisqa kutish
        String key = prefs().getString(KEY_GEMINI, "");
        ui.postDelayed(key.isEmpty() ? this::startRecognizer : () -> talk(key), 250);
    }

    private SharedPreferences prefs() { return getSharedPreferences(Actions.PREFS, MODE_PRIVATE); }

    // ===================== Gemini bilan suhbat =====================

    private void talk(String key) {
        if (!running || session != null) return;
        boolean always = prefs().getBoolean(KEY_ALWAYS, false);
        resume = always;
        userLine = "";
        jarvisLine = "";
        afterTalk = null;
        state = "Ulanyapman...";
        orb.show();
        orb.text("Eshitaman...");
        session = new GeminiSession(this, key, prefs().getString(KEY_VOICE, VOICES[0]), always ? 0 : IDLE_MS, new GeminiSession.Host() {
            @Override public void onReady() { state = "Suhbat ochiq, gapiravering"; }
            @Override public void onUserText(String s) {
                if (!jarvisLine.isEmpty()) { userLine = ""; jarvisLine = ""; }
                userLine += s;
                lastHeard = "«" + userLine.trim() + "»";
                orb.text(userLine.trim());
            }
            @Override public void onJarvisText(String s) {
                jarvisLine += s;
                state = jarvisLine.trim();
                orb.text(jarvisLine.trim());
            }
            @Override public JSONObject onTool(String name, JSONObject args) throws JSONException {
                Actions.Result r = actions.tool(name, args);
                JSONObject out = new JSONObject().put("result", r.say);
                if (r.intent == null) return out;
                if (!Settings.canDrawOverlays(JarvisService.this))
                    return out.put("result", "Bajarilmadi: boshqa ilovalar ustida ochish ruxsati berilmagan.");
                if (Intent.ACTION_CALL.equals(r.intent.getAction())) {
                    final Intent call = r.intent;
                    afterTalk = call;
                    ui.postDelayed(() -> { if (afterTalk == call) runAfterTalk(); }, 7000);
                } else {
                    try { launch(r.intent); }
                    catch (Exception e) { return out.put("result", "Bajarilmadi: ochilmadi."); }
                }
                return out;
            }
            @Override public void onQuiet() { runAfterTalk(); }
            @Override public void onEnd(GeminiSession.End why, String msg) { talkEnded(why, msg); }
        });
        session.start();
    }

    private void launch(Intent i) { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }

    private void runAfterTalk() {
        Intent i = afterTalk;
        afterTalk = null;
        if (i == null) return;
        try { launch(i); } catch (Exception e) { state = "Ochilmadi: " + e.getMessage(); }
    }

    private void talkEnded(GeminiSession.End why, String msg) {
        session = null;
        afterTalk = null;
        orb.hide();
        if (why == GeminiSession.End.ASLEEP || why == GeminiSession.End.ERROR) resume = false;
        if (!running) return;
        ui.postDelayed(() -> {
            if (!running || session != null) return;
            startWake();
            if (msg != null) state = msg + " («Hey Jarvis» bilan qayta urining)";
        }, 400);
    }

    private void startRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            reply("Telefonda Google ovoz xizmati topilmadi.", null);
            return;
        }
        recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle b) { }
            @Override public void onBeginningOfSpeech() { }
            @Override public void onRmsChanged(float v) { }
            @Override public void onBufferReceived(byte[] b) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onPartialResults(Bundle b) { }
            @Override public void onEvent(int t, Bundle b) { }

            @Override public void onError(int e) {
                dropRecognizer();
                String s = "Eshitmadim.";
                if (e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) s = "Internet yo'q.";
                else if (e != SpeechRecognizer.ERROR_NO_MATCH && e != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) lastHeard = "Ovoz xizmati xatosi: " + e;
                reply(s, null);
            }

            @Override public void onResults(Bundle b) {
                dropRecognizer();
                onHeard(b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION));
            }
        });
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uz-UZ");
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "uz-UZ");
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        recognizer.startListening(i);
        ui.postDelayed(watchdog, 15000);
    }

    private void dropRecognizer() {
        ui.removeCallbacks(watchdog);
        if (recognizer != null) { recognizer.destroy(); recognizer = null; }
    }

    private void onHeard(ArrayList<String> results) {
        if (results == null || results.isEmpty()) { reply("Eshitmadim.", null); return; }
        CommandParser.Command cmd = CommandParser.best(results);
        lastHeard = "«" + (cmd.type == CommandParser.Type.UNKNOWN ? results.get(0) : cmd.text) + "»";
        if (cmd.type == CommandParser.Type.STOP) { reply("Xo'p, dam olaman.", this::stopSelf); return; }

        Actions.Result r = actions.prepare(cmd);
        if (r.intent != null && !Settings.canDrawOverlays(this)) {
            reply("Boshqa ilovalar ustida ochish ruxsatini bering.", null);
            return;
        }
        reply(r.say, r.intent == null ? null : () -> {
            try { startActivity(r.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (Exception e) { state = "Ochilmadi: " + e.getMessage(); }
        });
    }

    // ===================== Javob =====================

    /** Avval gapiradi, keyin amalni bajaradi, so'ng yana "Hey Jarvis"ni kutadi. */
    private void reply(String text, Runnable then) {
        state = text;
        final Runnable next = () -> {
            if (!running) return;
            if (then != null) then.run();
            if (running) ui.postDelayed(() -> { if (running) startWake(); }, 1200);
        };
        afterSpeech = next;
        if (!ttsReady || tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "r") != TextToSpeech.SUCCESS) speechDone();
        else ui.postDelayed(() -> { if (afterSpeech == next) speechDone(); }, 10000);
    }

    private void speechDone() {
        Runnable r = afterSpeech;
        afterSpeech = null;
        if (r != null) r.run();
    }
}
