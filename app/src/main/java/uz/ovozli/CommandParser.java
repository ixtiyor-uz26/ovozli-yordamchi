package uz.ovozli;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Ovozdan kelgan matnni buyruqqa aylantiradi.
 * Android'ga bog'liq emas, shuning uchun alohida sinab ko'rish mumkin.
 */
public class CommandParser {

    public enum Type { CALL, YOUTUBE, OPEN, TIME, TORCH_ON, TORCH_OFF, STOP, UNKNOWN }

    public static class Command {
        public final Type type;
        public final String arg;   // kimga qo'ng'iroq / nima qidirish / qaysi ilova
        public final String text;  // tozalangan asl matn

        Command(Type type, String arg, String text) {
            this.type = type;
            this.arg = arg;
            this.text = text;
        }

        @Override
        public String toString() { return type + "(" + arg + ")"; }
    }

    // ---------- Matnni tozalash ----------

    private static final String[][] CYR = {
        {"шч", "shch"}, {"ш", "sh"}, {"ч", "ch"}, {"ё", "yo"}, {"ю", "yu"}, {"я", "ya"},
        {"ў", "o'"}, {"ғ", "g'"}, {"қ", "q"}, {"ҳ", "h"}, {"ц", "ts"}, {"щ", "sh"},
        {"а", "a"}, {"б", "b"}, {"в", "v"}, {"г", "g"}, {"д", "d"}, {"е", "e"}, {"ж", "j"},
        {"з", "z"}, {"и", "i"}, {"й", "y"}, {"к", "k"}, {"л", "l"}, {"м", "m"}, {"н", "n"},
        {"о", "o"}, {"п", "p"}, {"р", "r"}, {"с", "s"}, {"т", "t"}, {"у", "u"}, {"ф", "f"},
        {"х", "x"}, {"ъ", "'"}, {"ы", "i"}, {"ь", ""}, {"э", "e"}
    };

    /** Kichik harf, kirill → lotin, apostroflarni bir xil qilish, tinish belgilarini olib tashlash. */
    public static String normalize(String s) {
        if (s == null) return "";
        String t = s.toLowerCase(Locale.ROOT);
        for (String[] p : CYR) t = t.replace(p[0], p[1]);
        t = t.replaceAll("[‘’ʻʼ`´]", "'");
        t = t.replaceAll("[^a-z0-9' +]", " ");
        t = t.replaceAll("\\s+", " ").trim();
        return t;
    }

    /** Apostroflarsiz variant (solishtirish uchun): "qo'ng'iroq" → "qongiroq". */
    public static String flat(String s) {
        return normalize(s).replace("'", "");
    }

    // ---------- Kalit so'zlar ----------

    private static final String[] CALL_WORDS = {
        "qongiroq qil", "qongiroq qilib ber", "qongiroq", "qongiroqlash",
        "telefon qil", "telefon qilib ber", "tel qil", "tel qilib ber", "telefon",
        "zvonit", "zvon qil", "pozvoni", "chaqir"
    };

    private static final String[] YOUTUBE_WORDS = {
        "youtubedan", "youtubeda", "youtubega", "youtube", "you tube",
        "yutubdan", "yutubda", "yutubga", "yutub", "yutubi", "utubdan", "utub"
    };

    private static final String[] MUSIC_WORDS = {"musiqa", "qoshiq", "qoshigini", "qoshiqni", "video", "klip"};

    private static final String[] OPEN_WORDS = {
        "ochib ber", "ishga tushir", "ichiga kir", "kirib ber", "kir", "och", "ochgin", "kirgin", "ot"
    };

    private static final String[] FILLER = {
        "iltimos", "menga", "hozir", "tezda", "tez", "ber", "qil", "qoy", "qoyib", "qoyib ber",
        "qoygin", "yoq", "top", "topib", "ijro et", "ijro", "eshittir", "ko'rsat", "korsat"
    };

    // ---------- Asosiy funksiya ----------

    public static Command parse(String raw) {
        String text = normalize(raw);
        // Gap boshidagi "hey jarvis" chaqiruvini olib tashlash
        String f = " " + flat(raw).replaceFirst("^((hey|ey|xey|hay|xay) )?(jarvis|jarviz|djarvis|djarvis) ?", "") + " ";

        // 0) Qisqa buyruqlar
        if (f.matches(" (uxla|toxta|dam ol|ozingni ochir) ")) return new Command(Type.STOP, "", text);
        if (f.matches(".* soat (necha|nechi|nechchi|qancha).*")) return new Command(Type.TIME, "", text);
        if (f.matches(".* (fonar|chiroq|chirog)\\w* .*"))
            return new Command(f.matches(".* ochir\\w* .*") ? Type.TORCH_OFF : Type.TORCH_ON, "", text);

        // 1) Qo'ng'iroq
        for (String w : CALL_WORDS) {
            if (f.contains(" " + w + " ") || f.endsWith(" " + w + " ")) {
                String who = f.replace(" " + w + " ", " ");
                for (String x : CALL_WORDS) who = (" " + who + " ").replace(" " + x + " ", " ");
                who = removeWords(who, FILLER);
                who = stripSuffix(who.trim());
                return new Command(Type.CALL, who, text);
            }
        }

        // 2) YouTube / musiqa
        boolean yt = containsAny(f, YOUTUBE_WORDS);
        boolean music = containsAny(f, MUSIC_WORDS);
        if (yt || music) {
            String q = removeWords(f, YOUTUBE_WORDS);
            q = removeWords(q, FILLER);
            q = removeWords(q, OPEN_WORDS);
            q = q.trim();
            if (q.isEmpty()) q = "musiqa";
            return new Command(Type.YOUTUBE, q, text);
        }

        // 3) Ilovani ochish
        for (String w : OPEN_WORDS) {
            if (f.contains(" " + w + " ")) {
                String app = removeWords(f, OPEN_WORDS);
                app = removeWords(app, FILLER);
                app = stripSuffix(app.trim());
                if (!app.isEmpty()) return new Command(Type.OPEN, app, text);
            }
        }

        return new Command(Type.UNKNOWN, text, text);
    }

    /** Aytilishi bo'yicha kalit: "Claude Duet", "Klod duet", "cloude duet" bir-biriga yaqin chiqadi. */
    static String sound(String s) {
        String t = flat(s).replaceAll("[^a-z0-9]", "");
        String[][] r = {{"ck", "k"}, {"ch", "4"}, {"sh", "6"}, {"ph", "f"}, {"th", "t"}, {"oo", "u"}, {"ee", "i"}, {"ou", "o"}, {"au", "o"},
                {"c", "k"}, {"q", "k"}, {"w", "v"}, {"x", "h"}, {"y", "i"}};
        for (String[] p : r) t = t.replace(p[0], p[1]);
        t = t.replaceAll("(.)\\1+", "$1");
        return t.length() > 3 && t.endsWith("e") ? t.substring(0, t.length() - 1) : t;
    }

    /** 0..1: ikki nom aytilishi qanchalik o'xshash. */
    static float similar(String a, String b) {
        String x = sound(a), y = sound(b);
        if (x.isEmpty() || y.isEmpty()) return 0f;
        int[] d = new int[y.length() + 1];
        for (int j = 0; j < d.length; j++) d[j] = j;
        for (int i = 1; i <= x.length(); i++) {
            int diag = d[0];
            d[0] = i;
            for (int j = 1; j < d.length; j++) {
                int up = d[j];
                d[j] = Math.min(Math.min(d[j] + 1, d[j - 1] + 1), diag + (x.charAt(i - 1) == y.charAt(j - 1) ? 0 : 1));
                diag = up;
            }
        }
        return 1f - (float) d[y.length()] / Math.max(x.length(), y.length());
    }

    /** Ilova nomi so'ralganiga qanchalik mos: 1 = aynan o'zi. */
    static float appScore(String want, String label) {
        String w = flat(want), l = flat(label);
        if (w.isEmpty() || l.isEmpty()) return 0f;
        if (w.equals(l)) return 1f;
        float s = similar(want, label);
        if (w.length() > 2 && l.startsWith(w + " ")) s = Math.max(s, 0.95f);
        else if (w.length() > 2 && (" " + l + " ").contains(" " + w + " ")) s = Math.max(s, 0.9f);
        else if (w.length() > 3 && l.startsWith(w)) s = Math.max(s, 0.85f);
        else if (l.length() > 3 && w.startsWith(l + " ")) s = Math.max(s, 0.8f);
        return Math.min(s, 0.99f);
    }

    /** Yuborish, o'chirish, to'lash kabi qaytarib bo'lmaydigan tugmami. */
    static boolean risky(String s) {
        String f = " " + flat(s) + " ";
        return f.matches(".* (yubor|jonat|send|otprav|delete|remove|udal|ochir|tola|tolov|pay |payment|oplat|kup|buy|order|zakaz|buyurtma|sotib|"
                + "tasdiq|confirm|podtver|publish|opublik|joylash|post |share|podel|ulash|blok|block|zablok|chiqish|viyti|vixod|logout|log out|sign out|"
                + "obuna|subscribe|podpis|qabul|accept|prinyat|agree|soglas|rozi|install|ornat|ustanov|allow|razresh|ruxsat|sil |kaldir|transfer|perev|otkaz).*");
    }

    /** Bank, to'lov, parol ilovalari: ekrani o'qilmaydi. */
    static boolean privateApp(String pkg, String label) {
        String s = (pkg + " " + label).toLowerCase(Locale.ROOT) + " " + flat(label);
        return s.matches("(?s).*(bank|payme|paynet|\\bpay\\b|\\bclick\\b|clickuz|ssdsoftware|uzum|apelsin|anorbank|\\btbc|alif|humans|kapital|hamkor|ipak|\\bsqb|"
                + "\\bnbu|zoomrad|beepul|\\boson\\b|joyda|octo|davr|asaka|agrobank|trastpay|xazna|wallet|hamyon|koshel|\\bcard|karta m|humo|uzcard|"
                + "authenticator|password|parol|keepass|bitwarden|lastpass|dashlane|protonpass|binance|bybit|crypto|kripto|metamask|metatrader|exness|visa|mastercard|soliq|myid|oneid).*");
    }

    /** Karta raqamiga o'xshash 13-19 xonali sonlarni yashiradi. */
    static String maskCards(String s) {
        return s.replaceAll("(?<!\\d)\\d(?:[ -]?\\d){12,18}(?!\\d)", "[karta raqami yashirildi]");
    }

    /** Aytilgan raqamni tozalaydi: 9 xonali bo'lsa +998 qo'shadi. Yaroqsiz bo'lsa null. */
    static String phone(String s) {
        String d = s.replaceAll("\\D", "");
        if (d.length() == 9) return "+998" + d;
        if (d.length() == 12 && d.startsWith("998")) return "+" + d;
        if (s.trim().startsWith("+") && d.length() >= 10 && d.length() <= 15) return "+" + d;
        return d.length() >= 3 && d.length() <= 5 || d.length() == 7 || d.length() == 11 ? d : null;
    }

    /** Tanilgan variantlardan birinchi tushunarlisini tanlaydi. */
    public static Command best(List<String> results) {
        for (String r : results) {
            Command c = parse(r);
            if (c.type != Type.UNKNOWN) return c;
        }
        return parse(results.get(0));
    }

    // ---------- Yordamchi funksiyalar ----------

    private static boolean containsAny(String padded, String[] words) {
        for (String w : words) if (padded.contains(" " + w + " ")) return true;
        return false;
    }

    private static String removeWords(String s, String[] words) {
        String r = " " + s.trim() + " ";
        // uzunroq iboralarni avval olib tashlash
        List<String> list = new ArrayList<>(Arrays.asList(words));
        list.sort((a, b) -> b.length() - a.length());
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String w : list) {
                String n = r.replace(" " + w + " ", " ");
                if (!n.equals(r)) { r = n; changed = true; }
            }
        }
        return r.replaceAll("\\s+", " ").trim();
    }

    /** "onamga" → "onam", "telegramga" → "telegram", "dadamni" → "dadam". */
    public static String stripSuffix(String w) {
        String s = w.trim();
        String[] suf = {"larga", "lariga", "imga", "iga", "ga", "ka", "qa", "ni", "dan", "da", "ning"};
        // faqat oxirgi so'zga qo'llanadi
        int sp = s.lastIndexOf(' ');
        String head = sp >= 0 ? s.substring(0, sp + 1) : "";
        String last = sp >= 0 ? s.substring(sp + 1) : s;
        for (String x : suf) {
            if (last.length() > x.length() + 2 && last.endsWith(x)) {
                last = last.substring(0, last.length() - x.length());
                break;
            }
        }
        return (head + last).trim();
    }

    /** Qarindoshlik so'zlarining sinonimlari: "oyim", "onajon" → "onam" va h.k. */
    public static String canonicalKin(String name) {
        String n = flat(name);
        if (n.matches("(onam|onajon|oyim|oyijon|oyi|ona|mama|mamam|ayam|ayajon|apam|onamla)")) return "onam";
        if (n.matches("(dadam|dadajon|dada|otam|otajon|ota|papa|papam|adam)")) return "dadam";
        return n;
    }
}
