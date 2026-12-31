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
import android.net.Uri;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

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

        // Maxsus holatlar
        if (n.startsWith("sozlama") || n.startsWith("nastroy")) return opening(name, new Intent(Settings.ACTION_SETTINGS));
        if (n.startsWith("kamera") || n.startsWith("kamer")) return opening(name, new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA));

        String[][] known = {
            {"telegram", "org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"},
            {"youtube", "com.google.android.youtube"}, {"yutub", "com.google.android.youtube"},
            {"instagram", "com.instagram.android"}, {"instagra", "com.instagram.android"},
            {"whatsapp", "com.whatsapp"}, {"vatsap", "com.whatsapp"}, {"vatsapp", "com.whatsapp"},
            {"olx", "uz.olx.android", "com.olx.southasia", "pl.tablica"},
            {"click", "air.com.ssdsoftwaresolutions.clickuz"}, {"payme", "uz.dida.payme"},
            {"yandex", "ru.yandex.taxi", "ru.yandex.searchplugin"}, {"taksi", "ru.yandex.taxi"},
            {"chrome", "com.android.chrome"}, {"brauzer", "com.android.chrome"},
            {"gmail", "com.google.android.gm"}, {"xarita", "com.google.android.apps.maps"},
            {"karta", "com.google.android.apps.maps"}, {"tiktok", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill"}
        };
        for (String[] k : known) {
            if (n.startsWith(k[0]) || k[0].startsWith(n)) {
                for (int j = 1; j < k.length; j++) {
                    Intent li = ctx.getPackageManager().getLaunchIntentForPackage(k[j]);
                    if (li != null) return opening(name, li);
                }
            }
        }

        // Telefondagi barcha ilovalar ichidan nomi bo'yicha qidirish
        Intent main = new Intent(Intent.ACTION_MAIN);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = ctx.getPackageManager().queryIntentActivities(main, 0);
        ResolveInfo best = null;
        int bestScore = 0;
        for (ResolveInfo ri : apps) {
            String label = CommandParser.flat(String.valueOf(ri.loadLabel(ctx.getPackageManager())));
            int score = 0;
            if (label.equals(n)) score = 3;
            else if (label.startsWith(n) || n.startsWith(label)) score = 2;
            else if (label.contains(n)) score = 1;
            if (score > bestScore) { bestScore = score; best = ri; }
        }
        if (best != null) {
            Intent li = ctx.getPackageManager().getLaunchIntentForPackage(best.activityInfo.packageName);
            if (li != null) return opening(name, li);
        }
        return new Result(name + " ilovasi topilmadi.", null);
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
