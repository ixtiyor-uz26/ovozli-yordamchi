package uz.ovozli;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ_SPEECH = 1;
    private static final int REQ_PERMS = 2;

    private static final int GREEN = Color.parseColor("#0d6b56");
    private static final int GREEN_LIGHT = Color.parseColor("#e6f2ef");

    private TextView status;
    private TextView heard;
    private LinearLayout peopleBox;
    private Actions actions;
    private Button jarvis;
    private TextView sens, voiceState, screenState;
    private Button enroll;
    private boolean jarvisWasOn = false;
    private final Runnable tick = this::refresh;

    // ===================== Ekran =====================

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        actions = new Actions(this);
        getWindow().setStatusBarColor(GREEN);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(32));
        root.setBackgroundColor(Color.WHITE);
        scroll.addView(root);

        TextView title = text("Ovozli yordamchi", 26, true, GREEN);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        Button mic = new Button(this);
        mic.setText("🎤");
        mic.setTextSize(48);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(GREEN);
        mic.setBackground(circle);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(150), dp(150));
        mp.gravity = Gravity.CENTER_HORIZONTAL;
        mp.topMargin = dp(24);
        root.addView(mic, mp);
        mic.setOnClickListener(v -> listen());

        status = text("Tugmani bosing va gapiring", 17, false, Color.DKGRAY);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(16), 0, 0);
        root.addView(status);

        heard = text("", 15, false, Color.GRAY);
        heard.setGravity(Gravity.CENTER);
        root.addView(heard);

        jarvis = button("Jarvisni yoqish");
        jarvis.setOnClickListener(v -> toggleJarvis());
        root.addView(jarvis);
        sens = text("", 14, false, Color.GRAY);
        sens.setGravity(Gravity.CENTER);
        sens.setPadding(0, dp(12), 0, dp(12));
        sens.setOnClickListener(v -> nextSensitivity());
        root.addView(sens);
        root.addView(text("Yoqilgach, «Hey Jarvis» deng va gapiravering. Tugatish uchun «uxla» deng yoki ekrandagi sharni bosing.", 14, false, Color.DKGRAY));

        root.addView(section("Gemini (Jarvisning miyasi va ovozi)"));
        SharedPreferences sp = getSharedPreferences(Actions.PREFS, MODE_PRIVATE);
        TextView keyState = text("", 14, false, Color.DKGRAY);
        Runnable showKey = () -> keyState.setText(sp.getString(JarvisService.KEY_GEMINI, "").isEmpty()
                ? "Kalit kiritilmagan. Kalitsiz Jarvis gapirmaydi, faqat yozib javob beradi." : "Kalit saqlangan ✓");
        showKey.run();
        root.addView(keyState);
        Button getKey = button("1. Bepul kalit olish (AI Studio)");
        getKey.setOnClickListener(v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))));
        root.addView(getKey);
        EditText key = edit("2. Kalitni shu yerga qo'ying", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(key);
        Button saveKey = button("3. Kalitni saqlash");
        saveKey.setOnClickListener(v -> {
            String k = key.getText().toString().replaceAll("\\s", "");
            if (k.isEmpty()) { toast("Kalitni qo'ying"); return; }
            sp.edit().putString(JarvisService.KEY_GEMINI, k).apply();
            key.setText("");
            showKey.run();
            toast("Saqlandi");
        });
        root.addView(saveKey);
        Button voice = button("");
        Runnable showVoice = () -> voice.setText("Ovoz: " + sp.getString(JarvisService.KEY_VOICE, JarvisService.VOICES[0]) + " (almashtirish)");
        showVoice.run();
        voice.setOnClickListener(v -> {
            int i = Arrays.asList(JarvisService.VOICES).indexOf(sp.getString(JarvisService.KEY_VOICE, JarvisService.VOICES[0]));
            sp.edit().putString(JarvisService.KEY_VOICE, JarvisService.VOICES[(i + 1) % JarvisService.VOICES.length]).apply();
            showVoice.run();
        });
        root.addView(voice);
        Switch always = new Switch(this);
        always.setText("Doim eshitsin (suhbat o'zi yopilmaydi)");
        always.setTextSize(16);
        always.setPadding(0, dp(16), 0, dp(4));
        always.setChecked(sp.getBoolean(JarvisService.KEY_ALWAYS, false));
        always.setOnCheckedChangeListener((v, on) -> sp.edit().putBoolean(JarvisService.KEY_ALWAYS, on).apply());
        root.addView(always);
        root.addView(text("O'chiq bo'lsa: suhbat 5 daqiqa jimlikdan keyin yopiladi. Yoniq bo'lsa: yoningizdagi barcha gaplar Google'ga uzatiladi va batareya tezroq tugaydi. O'zgarish keyingi suhbatdan ishlaydi.", 13, false, Color.GRAY));

        root.addView(section("Mening ovozim"));
        voiceState = text("", 14, false, Color.DKGRAY);
        root.addView(voiceState);
        enroll = button("Ovozimni o'rgatish (20 soniya)");
        enroll.setOnClickListener(v -> enrollDialog());
        root.addView(enroll);
        Switch onlyMe = new Switch(this);
        onlyMe.setText("Faqat mening ovozimga javob bersin");
        onlyMe.setTextSize(16);
        onlyMe.setPadding(0, dp(16), 0, dp(4));
        onlyMe.setChecked(sp.getBoolean(SpeakerId.KEY_ONLY_ME, true));
        onlyMe.setOnCheckedChangeListener((v, on) -> {
            sp.edit().putBoolean(SpeakerId.KEY_ONLY_ME, on).apply();
            restartNote();
        });
        root.addView(onlyMe);

        root.addView(section("Ekranni ko'rish"));
        screenState = text("", 14, false, Color.DKGRAY);
        root.addView(screenState);
        Button screen = button("Ruxsatni yoqish yoki o'chirish");
        screen.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Jarvis ekranni faqat siz so'raganda o'qiydi. O'qilgan yozuv, jumladan yozishmalar, javob uchun Google Gemini'ga yuboriladi. Bank, to'lov va parol ilovalari o'qilmaydi.\n\nKeyingi oynada «O'rnatilgan ilovalar» ichidan «Ovozli yordamchi»ni topib yoqing.")
                .setPositiveButton("Davom etish", (d, w) -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
                .setNegativeButton("Bekor", null).show());
        root.addView(screen);

        root.addView(section("Masalan:"));
        root.addView(text("• «Onamga telefon qil»\n• «Dadamga qo'ng'iroq qil»\n• «YouTube'dan Shoxrux qo'shig'ini qo'y»\n• «Musiqa qo'y»\n• «Telegramga kir»\n• «Instagramni och»\n• «Soat necha?»\n• «Fonarni yoq»\n• «Jarvis, uxla» (o'chadi)", 15, false, Color.DKGRAY));

        root.addView(section("Yaqinlarim (tez qo'ng'iroq uchun)"));
        root.addView(text("Nom va raqam qo'shing. «Onam» deb saqlasangiz, «onamga», «oyimga» desangiz ham tushunadi. O'chirish uchun ustiga bosib turing.", 13, false, Color.GRAY));
        peopleBox = new LinearLayout(this);
        peopleBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(peopleBox);

        EditText name = edit("Nomi (masalan: Onam)", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        EditText phone = edit("Raqami (+998...)", InputType.TYPE_CLASS_PHONE);
        root.addView(name);
        root.addView(phone);
        Button add = button("Qo'shish");
        root.addView(add);
        add.setOnClickListener(v -> {
            String n = name.getText().toString().trim();
            String p = phone.getText().toString().trim();
            if (n.isEmpty() || p.isEmpty()) { toast("Nom va raqamni yozing"); return; }
            List<String[]> list = actions.people();
            list.add(new String[]{n, p});
            actions.savePeople(list);
            name.setText("");
            phone.setText("");
            renderPeople();
        });

        root.addView(section("Ruxsatlar"));
        Button perms = button("Kerakli ruxsatlarni berish");
        root.addView(perms);
        perms.setOnClickListener(v -> askPerms());

        setContentView(scroll);
        renderPeople();
        askPerms();

        // Ilova ochilishi bilan darhol tinglay boshlaydi
        if (b == null && !JarvisService.running && missingPerms().isEmpty()) mic.postDelayed(this::listen, 400);
    }

    // ===================== Ovozni tanish =====================

    private void listen() {
        if (JarvisService.running) {
            startService(new Intent(this, JarvisService.class).setAction(JarvisService.ACTION_LISTEN));
            return;
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uz-UZ");
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "uz-UZ");
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Gapiring...");
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        try {
            startActivityForResult(i, REQ_SPEECH);
            status.setText("Tinglayapman...");
        } catch (ActivityNotFoundException e) {
            status.setText("Telefonda ovozni tanish xizmati yo'q. Play Market'dan «Google» ilovasini o'rnating.");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_SPEECH) return;
        if (res != RESULT_OK || data == null) { status.setText("Eshitmadim. Qaytadan bosing."); return; }
        ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (results == null || results.isEmpty()) { status.setText("Eshitmadim. Qaytadan bosing."); return; }

        CommandParser.Command cmd = CommandParser.best(results);
        heard.setText("«" + results.get(0) + "»");
        Actions.Result r = actions.prepare(cmd);
        status.setText(r.say);
        if (r.intent != null) {
            try { startActivity(r.intent); } catch (Exception e) { status.setText("Ochilmadi."); }
        }
    }

    // ===================== Jarvis rejimi =====================

    private void toggleJarvis() {
        Intent i = new Intent(this, JarvisService.class);
        if (JarvisService.running) { stopService(i); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("Avval mikrofonga ruxsat bering");
            askPerms();
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            new AlertDialog.Builder(this)
                    .setMessage("Jarvis boshqa ilovalarni o'zi ocha olishi uchun bitta ruxsat kerak. Keyingi oynada «Ovozli yordamchi»ni topib, ruxsatni yoqing va orqaga qayting.")
                    .setPositiveButton("Ochish", (d, w) -> startActivity(new Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))))
                    .show();
            return;
        }
        startForegroundService(i);
    }

    private void refresh() {
        boolean on = JarvisService.running;
        jarvis.setText(on ? "Jarvisni o'chirish" : "Jarvisni yoqish");
        if (on) {
            status.setText(JarvisService.state);
            heard.setText(JarvisService.lastHeard);
        } else if (jarvisWasOn) {
            status.setText("Jarvis o'chirilgan");
        }
        jarvisWasOn = on;
        float t = getSharedPreferences(Actions.PREFS, MODE_PRIVATE).getFloat(JarvisService.KEY_THRESHOLD, 0.5f);
        String level = t < 0.4f ? "yuqori" : t > 0.6f ? "past" : "o'rta";
        sens.setText("Sezgirlik: " + level + " (o'zgartirish uchun bosing)"
                + (on ? "\nOxirgi eshitilgani: " + Math.round(JarvisService.lastScore * 100) + "%, kerak: " + Math.round(t * 100) + "%" : ""));
        screenState.setText(ScreenService.isOn() ? "Yoqilgan ✓ «Ekranda nima yozilgan?» deb so'rang." : "O'chiq. Jarvis ekranni ko'rmaydi.");
        boolean known = !getSharedPreferences(Actions.PREFS, MODE_PRIVATE).getString(SpeakerId.KEY_PRINT, "").isEmpty();
        voiceState.setText(!known ? "Ovozingiz hali o'rgatilmagan, hozir hammaga javob beradi."
                : "Ovozingiz saqlangan ✓" + (SpeakerId.lastScore >= 0 ? "  Oxirgi o'xshashlik: " + Math.round(SpeakerId.lastScore * 100) + "% (kerak: 38%)" : ""));
        jarvis.removeCallbacks(tick);
        jarvis.postDelayed(tick, 400);
    }

    // ===================== Ovozni o'rgatish =====================

    private static final String ENROLL_TEXT = "Hey Jarvis. Hey Jarvis. Mening ismim Ixtiyor, bu mening ovozim. "
            + "Bugun mijozlarga uchta kvartira ko'rsataman, keyin uyga qaytaman.\n\n"
            + "ENDI PASTROQ OVOZDA:\nHey Jarvis. Telegramni och va onamga telefon qil. "
            + "Ertaga soat sakkizga budilnik qo'y, keyin menga ob-havoni aytib ber.";

    private void restartNote() { if (JarvisService.running) toast("Jarvisni o'chirib, qayta yoqing"); }

    private void enrollDialog() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { askPerms(); return; }
        stopService(new Intent(this, JarvisService.class));
        new AlertDialog.Builder(this).setTitle("Boshlash bosilgach, ovoz chiqarib o'qing")
                .setMessage(ENROLL_TEXT)
                .setPositiveButton("Boshlash", (d, w) -> record())
                .setNegativeButton("Bekor", null).show();
    }

    private void record() {
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle("O'qing...").setMessage(ENROLL_TEXT).setCancelable(false).show();
        new Thread(() -> {
            String err = null;
            AudioRecord rec = null;
            try {
                Thread.sleep(500);
                rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 64000);
                rec.startRecording();
                List<short[]> all = new ArrayList<>();
                for (int i = 0; i < 200; i++) {
                    short[] c = new short[1600];
                    int got = 0;
                    while (got < c.length) {
                        int n = rec.read(c, got, c.length - got);
                        if (n <= 0) throw new Exception("Mikrofon ishlamadi.");
                        got += n;
                    }
                    all.add(c);
                    int left = 20 - i / 10;
                    if (i % 10 == 0) runOnUiThread(() -> dlg.setTitle("O'qing... " + left));
                }
                runOnUiThread(() -> dlg.setTitle("Tekshiryapman..."));
                String print = SpeakerId.get(this).enroll(all);
                getSharedPreferences(Actions.PREFS, MODE_PRIVATE).edit().putString(SpeakerId.KEY_PRINT, print).apply();
            } catch (Exception e) {
                err = e.getMessage();
            } finally {
                if (rec != null) rec.release();
            }
            final String msg = err;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                dlg.dismiss();
                new AlertDialog.Builder(this)
                        .setMessage(msg == null ? "Ovozingiz saqlandi. Endi Jarvisni yoqing." : msg)
                        .setPositiveButton("OK", null).show();
                refresh();
            });
        }, "enroll").start();
    }

    private void nextSensitivity() {
        SharedPreferences sp = getSharedPreferences(Actions.PREFS, MODE_PRIVATE);
        float t = sp.getFloat(JarvisService.KEY_THRESHOLD, 0.5f);
        sp.edit().putFloat(JarvisService.KEY_THRESHOLD, t < 0.4f ? 0.7f : t > 0.6f ? 0.5f : 0.3f).apply();
        refresh();
    }

    @Override
    protected void onResume() { super.onResume(); refresh(); }

    @Override
    protected void onPause() { jarvis.removeCallbacks(tick); super.onPause(); }

    // ===================== Yaqinlar ro'yxati =====================

    private void renderPeople() {
        peopleBox.removeAllViews();
        List<String[]> list = actions.people();
        if (list.isEmpty()) {
            peopleBox.addView(text("Hozircha hech kim qo'shilmagan.", 14, false, Color.GRAY));
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            String[] p = list.get(i);
            TextView row = text("📞  " + p[0] + "   " + p[1], 16, false, Color.BLACK);
            row.setPadding(dp(12), dp(12), dp(12), dp(12));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(GREEN_LIGHT);
            bg.setCornerRadius(dp(10));
            row.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(8);
            peopleBox.addView(row, lp);
            row.setOnClickListener(v -> startActivity(actions.dial(p[1], true)));
            row.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this)
                        .setMessage(p[0] + " o'chirilsinmi?")
                        .setPositiveButton("O'chirish", (d, w) -> {
                            List<String[]> l = actions.people();
                            if (idx < l.size()) l.remove(idx);
                            actions.savePeople(l);
                            renderPeople();
                        })
                        .setNegativeButton("Yo'q", null)
                        .show();
                return true;
            });
        }
    }

    // ===================== Ruxsatlar =====================

    private List<String> missingPerms() {
        List<String> all = new ArrayList<>(Arrays.asList(Manifest.permission.RECORD_AUDIO,
                Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS));
        if (Build.VERSION.SDK_INT >= 33) all.add(Manifest.permission.POST_NOTIFICATIONS);
        all.removeIf(p -> checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED);
        return all;
    }

    private void askPerms() {
        List<String> need = missingPerms();
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), REQ_PERMS);
    }

    // ===================== Kichik yordamchilar =====================

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int size, boolean bold, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView section(String s) {
        TextView t = text(s, 18, true, GREEN);
        t.setPadding(0, dp(28), 0, dp(6));
        return t;
    }

    private EditText edit(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setTextSize(16);
        return e;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(16);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(GREEN);
        bg.setCornerRadius(dp(12));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(52));
        lp.topMargin = dp(10);
        b.setLayoutParams(lp);
        return b;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
