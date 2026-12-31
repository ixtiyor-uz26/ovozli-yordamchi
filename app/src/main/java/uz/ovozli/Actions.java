package uz.ovozli;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.provider.AlarmClock;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.provider.Settings;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Buyruqni bajarishga tayyorlaydi: nima deyish va nimani ochish kerakligini qaytaradi. */
class Actions {

    static final String PREFS = "ovozli";
    private static final String KEY_PEOPLE = "people"; // "nom|raqam" qatorlari

    static class Result {
        final String say;
        final Intent intent; // null bo'lsa, hech narsa ochilmaydi
        Result(String say, Intent intent) { this.say = say; this.intent = intent; }
    }

    private final Context ctx;

    Actions(Context c) { ctx = c; }

    Result prepare(CommandParser.Command c) {
        switch (c.type) {
            case CALL: return call(c.arg);
            case YOUTUBE: return youtube(c.arg);
            case OPEN: return openApp(c.arg);
            case TIME:
                Calendar k = Calendar.getInstance();
                return new Result("Soat " + k.get(Calendar.HOUR_OF_DAY) + " dan " + k.get(Calendar.MINUTE) + " daqiqa o'tdi.", null);
            case TORCH_ON: return torch(true);
            case TORCH_OFF: return torch(false);
            default: return new Result("Tushunmadim.", null);
        }
    }

    /** Gemini chaqirgan funksiyalar. */
    Result tool(String name, JSONObject a, int userTurn) {
        switch (name) {
            case "call_contact": return callTool(a.optString("name"));
            case "call_number": {
                String num = CommandParser.phone(a.optString("number"));
                if (num == null) return new Result("Bajarilmadi: raqam to'liq emas, qaytadan so'ra.", null);
                Intent i = dial(num, true);
                return new Result(Intent.ACTION_CALL.equals(i.getAction()) ? num + " raqamiga qo'ng'iroq hozir boshlanadi."
                        : "Raqam terildi, yashil tugmani foydalanuvchi bosadi.", i);
            }
            case "open_app": return openApp(a.optString("name"));
            case "youtube_search": return youtube(a.optString("query"));
            case "flashlight": return torch(a.optBoolean("on"));
            case "set_volume": {
                AudioManager am = ctx.getSystemService(AudioManager.class);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int pc = Math.max(0, Math.min(100, a.optInt("percent", 50)));
                am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(max * pc / 100f), AudioManager.FLAG_SHOW_UI);
                return new Result("Ovoz " + pc + " foiz.", null);
            }
            case "set_alarm":
                return new Result("Budilnik so'rovi soat ilovasiga yuborildi.", new Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, a.optInt("hour")).putExtra(AlarmClock.EXTRA_MINUTES, a.optInt("minute"))
                        .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label", "Jarvis")).putExtra(AlarmClock.EXTRA_SKIP_UI, true));
            case "set_timer":
                return new Result("Taymer so'rovi soat ilovasiga yuborildi.", new Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, a.optInt("seconds", 60)).putExtra(AlarmClock.EXTRA_SKIP_UI, true));
            case "open_map":
                return new Result("Xarita ochildi.", new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(a.optString("place")))));
            case "write_sms": {
                List<String[]> m = matches(a.optString("name"));
                if (m.size() != 1) return new Result(describe(m), null);
                return new Result(m.get(0)[0] + " uchun SMS tayyor, yuborish tugmasini foydalanuvchi bosadi.",
                        new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", m.get(0)[1], null)).putExtra("sms_body", a.optString("text")));
            }
            case "write_telegram":
                return new Result("Telegram ochildi, kimga yuborishni foydalanuvchi tanlaydi.",
                        new Intent(Intent.ACTION_VIEW, Uri.parse("tg://msg?text=" + Uri.encode(a.optString("text")))));
            case "read_screen": return new Result(ScreenService.read(), null);
            case "tap_screen": return new Result(ScreenService.tap(a.optString("label"), userTurn), null);
            case "type_text": return new Result(ScreenService.type(a.optString("text")), null);
            case "scroll_screen": return new Result(ScreenService.scroll(!"up".equals(a.optString("direction"))), null);
            case "go_back": return new Result(ScreenService.back(), null);
            case "go_home":
                return new Result("Bosh ekran.", new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME));
            case "get_time": {
                int bat = ctx.getSystemService(BatteryManager.class).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                return new Result(new SimpleDateFormat("yyyy-MM-dd EEEE HH:mm", Locale.US).format(new Date()) + ", batareya " + bat + "%", null);
            }
            default: return new Result("Bunday funksiya yo'q.", null);
        }
    }

    private Result callTool(String who) {
        List<String[]> m = matches(who);
        if (m.size() != 1) return new Result(describe(m), null);
        Intent i = dial(m.get(0)[1], true);
        return Intent.ACTION_CALL.equals(i.getAction())
                ? new Result(m.get(0)[0] + "ga qo'ng'iroq hozir boshlanadi.", i)
                : new Result("Raqam terildi, qo'ng'iroq ruxsati yo'qligi uchun yashil tugmani foydalanuvchi bosadi.", i);
    }

    private static String describe(List<String[]> m) {
        if (m.isEmpty()) return "Bunday kontakt topilmadi.";
        StringBuilder sb = new StringBuilder("Bajarilmadi, bir nechta kontakt mos keldi, qaysi biri: ");
        for (int i = 0; i < Math.min(5, m.size()); i++) sb.append(i > 0 ? ", " : "").append(m.get(i)[0]);
        return sb.toString();
    }

    /** Eng yaxshi mos kelgan kontaktlar {nom, raqam}: aniq bittasi topilsa, ro'yxatda bitta bo'ladi. */
    private List<String[]> matches(String who) {
        List<String[]> out = new ArrayList<>();
        String w = CommandParser.flat(who), kin = CommandParser.canonicalKin(who);
        if (w.isEmpty()) return out;
        for (String[] p : people()) if (CommandParser.canonicalKin(p[0]).equals(kin)) { out.add(p); return out; }
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return out;
        int best = 1;
        try (Cursor cur = ctx.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER},
                null, null, null)) {
            while (cur != null && cur.moveToNext()) {
                String name = cur.getString(0), num = cur.getString(1);
                if (name == null || num == null) continue;
                String n = CommandParser.flat(name);
                int s = n.equals(w) || CommandParser.canonicalKin(name).equals(kin) ? 3 : (" " + n + " ").contains(" " + w + " ") ? 2 : n.contains(w) ? 1 : 0;
                if (s < best) continue;
                if (s > best) { best = s; out.clear(); }
                boolean dup = false;
                for (String[] o : out) dup |= sameNumber(o[1], num);
                if (!dup) out.add(new String[]{name, num});
            }
        } catch (Exception ignored) { }
        // Faqat qisman o'xshasa ham bir kishiga o'zi qo'ng'iroq qilmaydi, avval so'raydi
        if (best == 1 && out.size() == 1) out.add(new String[]{"boshqa odam", ""});
        return out;
    }

    private Result torch(boolean on) {
        try {
            CameraManager cm = ctx.getSystemService(CameraManager.class);
            for (String id : cm.getCameraIdList()) {
                if (Boolean.TRUE.equals(cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) {
                    cm.setTorchMode(id, on);
                    return new Result(on ? "Fonar yoqildi." : "Fonar o'chirildi.", null);
                }
            }
        } catch (Exception ignored) { }
        return new Result("Fonar ishlamadi.", null);
    }

    // ===================== 1) Qo'ng'iroq =====================

    private Result call(String who) {
        if (who == null || who.trim().isEmpty()) return new Result("Kimga qo'ng'iroq qilay?", null);
        String number = findInPeople(who);
        String shown = who;
        boolean sure = true;
        if (number == null) {
            String[] c = findInContacts(who);
            if (c != null) { shown = c[0]; number = c[1]; sure = !"taxmin".equals(c[2]); }
        }
        if (number == null) return new Result(who + " topilmadi.", null);
        // Noto'g'ri odamga tushib qolmaslik uchun: ishonch bo'lmasa, raqam faqat terib qo'yiladi
        if (!sure) return new Result("Aniq topolmadim. " + shown + " bo'lsa, yashil tugmani bosing.", dial(number, false));
        return new Result(shown + ", qo'ng'iroq qilyapman.", dial(number, true));
    }

    Intent dial(String number, boolean direct) {
        boolean ok = direct && ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED;
        return new Intent(ok ? Intent.ACTION_CALL : Intent.ACTION_DIAL, Uri.fromParts("tel", number.replace(" ", ""), null));
    }

    private static boolean sameNumber(String a, String b) {
        String x = a.replaceAll("\\D", ""), y = b.replaceAll("\\D", "");
        return x.substring(Math.max(0, x.length() - 9)).equals(y.substring(Math.max(0, y.length() - 9)));
    }

    private String findInPeople(String who) {
        String want = CommandParser.canonicalKin(who);
        for (String[] p : people()) {
            String have = CommandParser.canonicalKin(p[0]);
            if (have.equals(want)) return p[1];
        }
        for (String[] p : people()) {
            String have = CommandParser.flat(p[0]);
            String w = CommandParser.flat(who);
            if (!w.isEmpty() && !have.isEmpty() && (have.startsWith(w) || w.startsWith(have))) return p[1];
        }
        return null;
    }

    /** Telefon kontaktlaridan qidirish (kirill nomlar ham lotinga o'girilib solishtiriladi). */
    private String[] findInContacts(String who) {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null;
        String want = CommandParser.flat(CommandParser.canonicalKin(who));
        String wantRaw = CommandParser.flat(who);
        String[] best = null;
        int bestScore = 0;
        boolean tie = false;
        try (Cursor cur = ctx.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER},
                null, null, null)) {
            if (cur == null) return null;
            while (cur.moveToNext()) {
                String name = cur.getString(0);
                String num = cur.getString(1);
                if (name == null || num == null) continue;
                String n = CommandParser.flat(name);
                String nk = CommandParser.flat(CommandParser.canonicalKin(name));
                int score = 0;
                if (n.equals(wantRaw) || nk.equals(want)) score = 3;
                else if (n.startsWith(wantRaw + " ") || n.startsWith(want + " ")) score = 2;
                else if (n.contains(wantRaw) || n.contains(want)) score = 1;
                if (score > bestScore) { bestScore = score; best = new String[]{name, num, ""}; tie = false; }
                else if (score > 0 && score == bestScore && !sameNumber(best[1], num)) tie = true;
            }
        } catch (Exception ignored) { }
        // Aniq bitta odam bo'lsagina o'zi teradi
        if (best != null) best[2] = bestScore >= 2 && !tie ? "aniq" : "taxmin";
        return best;
    }

    // ===================== 2) YouTube =====================

    private Result youtube(String query) {
        Uri u = Uri.parse("https://www.youtube.com/results").buildUpon().appendQueryParameter("search_query", query).build();
        Intent i = new Intent(Intent.ACTION_VIEW, u);
        if (ctx.getPackageManager().getLaunchIntentForPackage("com.google.android.youtube") != null)
            i.setPackage("com.google.android.youtube");
        return new Result("YouTube'da " + query + " qidiryapman.", i);
    }

    // ===================== 3) Ilovani ochish =====================

    private Result openApp(String name) {
        String n = CommandParser.flat(name);
        if (n.isEmpty()) return new Result("Qaysi ilova ekanini tushunmadim.", null);

        // Maxsus holatlar
        if (n.startsWith("sozlama") || n.startsWith("nastroy")) return opening(name, new Intent(Settings.ACTION_SETTINGS));
        if (n.startsWith("kamera") || n.startsWith("kamer")) return opening(name, new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA));

        PackageManager pm = ctx.getPackageManager();
        List<ResolveInfo> apps = launchable(ctx);
        ResolveInfo best = null;
        float bestScore = 0f;
        for (ResolveInfo ri : apps) {
            float s = CommandParser.appScore(name, String.valueOf(ri.loadLabel(pm)));
            if (s > bestScore) { bestScore = s; best = ri; }
        }
        if (bestScore < 0.85f) {
            // Telefonda boshqacha yozilgan mashhur ilovalar
            String[][] known = {
                {"telegram", "org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"},
                {"yutub", "com.google.android.youtube"}, {"vatsap", "com.whatsapp"}, {"olx", "uz.olx.android", "com.olx.southasia", "pl.tablica"},
                {"yandex", "ru.yandex.taxi", "ru.yandex.searchplugin"}, {"taksi", "ru.yandex.taxi"}, {"brauzer", "com.android.chrome"},
                {"xarita", "com.google.android.apps.maps"}, {"karta", "com.google.android.apps.maps"}, {"pochta", "com.google.android.gm"}
            };
            for (String[] k : known) {
                if (!n.startsWith(k[0])) continue;
                for (int j = 1; j < k.length; j++) {
                    Intent li = pm.getLaunchIntentForPackage(k[j]);
                    if (li != null) return opening(name, li);
                }
            }
        }
        if (best != null && bestScore >= 0.7f) {
            Intent li = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(best.activityInfo.packageName, best.activityInfo.name);
            return opening(String.valueOf(best.loadLabel(pm)), li);
        }
        if (best != null && bestScore >= 0.45f)
            return new Result(name + " topilmadi. Eng o'xshashi: " + best.loadLabel(pm) + ". Shumi deb so'ra.", null);
        return new Result(name + " ilovasi topilmadi.", null);
    }

    private static List<ResolveInfo> launchable(Context c) {
        return c.getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
    }

    /** O'rnatilgan ilovalar nomlari: Gemini eshitganini shu ro'yxatdan tanlaydi. */
    static String appNames(Context c) {
        java.util.TreeSet<String> names = new java.util.TreeSet<>();
        for (ResolveInfo ri : launchable(c)) names.add(String.valueOf(ri.loadLabel(c.getPackageManager())).replaceAll("[\\s;]+", " ").trim());
        StringBuilder sb = new StringBuilder();
        for (String s : names) if (sb.length() < 6000) sb.append(sb.length() > 0 ? "; " : "").append(s);
        return sb.toString();
    }

    private Result opening(String name, Intent i) { return new Result(name + " ochilyapti.", i); }

    // ===================== Yaqinlar ro'yxati =====================

    List<String[]> people() {
        List<String[]> out = new ArrayList<>();
        String raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PEOPLE, "");
        for (String line : raw.split("\n")) {
            int i = line.indexOf('|');
            if (i > 0) out.add(new String[]{line.substring(0, i), line.substring(i + 1)});
        }
        return out;
    }

    void savePeople(List<String[]> list) {
        StringBuilder sb = new StringBuilder();
        for (String[] p : list) sb.append(p[0].replace("|", " ")).append('|').append(p[1]).append('\n');
        SharedPreferences.Editor e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        e.putString(KEY_PEOPLE, sb.toString()).apply();
    }
}
