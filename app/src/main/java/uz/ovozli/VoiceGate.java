package uz.ovozli;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Gaplarni ajratadi va faqat egasining ovoziga o'xshaganini o'tkazadi. Bo'lak: 100 ms. */
class VoiceGate {
    interface Judge { float score(short[] pcm); }

    static final float STRICT = 0.38f, SHORT = 0.30f;
    private enum St { IDLE, PENDING, OPEN, DENIED }

    private final Judge judge;
    private final ArrayDeque<short[]> pre = new ArrayDeque<>();
    private final List<short[]> pending = new ArrayList<>();
    private St st = St.IDLE;
    private final float[] recent = new float[25];   // oxirgi 2.5 soniya balandligi
    private int seen = 0;
    private int voiced, silent, tail, sinceOwner = 10000;
    boolean talking;     // hozir egasi gapiryapti
    boolean denied;      // oxirgi gap begonaniki bo'ldi

    /** j = null: ovoz egasi tekshirilmaydi, faqat gap va shovqin ajratiladi. */
    VoiceGate(Judge j) { judge = j; }

    static float rms(short[] a) {
        double s = 0;
        for (short v : a) s += (double) v * v;
        return (float) Math.sqrt(s / a.length);
    }

    /** raw: mikrofondan, loud: kuchaytirilgan. Gemini'ga yuboriladigan bo'laklar qaytadi. */
    List<short[]> feed(short[] raw, short[] loud) {
        List<short[]> out = new ArrayList<>();
        float r = rms(raw);
        recent[seen++ % recent.length] = r;
        // Fon shovqini = oxirgi soniyalardagi eng jim lahza; gap orasida doim shunday lahza bo'ladi
        float noise = Float.MAX_VALUE;
        for (int i = 0; i < Math.min(seen, recent.length); i++) noise = Math.min(noise, recent[i]);
        if (seen < 12) noise = Math.min(noise, 60f);
        boolean speech = r > Math.max(noise * 2.2f, 20f);
        sinceOwner++;
        silent = speech ? 0 : silent + 1;

        switch (st) {
            case IDLE:
                if (speech) {
                    pending.clear();
                    pending.addAll(pre);
                    pre.clear();
                    pending.add(loud);
                    voiced = 1;
                    st = St.PENDING;
                } else {
                    pre.add(loud);
                    if (pre.size() > 3) pre.poll();
                    if (tail > 0) { tail--; out.add(new short[raw.length]); }
                }
                break;
            case PENDING:
                pending.add(loud);
                if (speech) voiced++;
                boolean ended = silent >= 3;
                if (ended && voiced < 2) { st = St.IDLE; break; }     // taqillash, shovqin
                if (judge == null ? ended || voiced >= 3 : ended || (speech && (voiced == 10 || voiced == 20))) {
                    boolean brief = voiced < 10 && sinceOwner < 200;
                    if (judge == null || judge.score(join(pending)) >= (brief ? SHORT : STRICT)) {
                        out.addAll(pending);
                        pending.clear();
                        denied = false;
                        sinceOwner = 0;
                        st = St.OPEN;
                    } else if (ended || voiced >= 20) {
                        pending.clear();
                        denied = true;
                        st = ended ? St.IDLE : St.DENIED;
                    }
                }
                break;
            case OPEN:
                // Gap tugashi bilan toza jimlik yuboramiz: Gemini shovqinni gap deb kutib qolmaydi
                out.add(silent > 2 ? new short[raw.length] : loud);
                sinceOwner = 0;
                if (silent >= 8) { st = St.IDLE; tail = 10; }
                break;
            case DENIED:
                if (silent >= 8) st = St.IDLE;
                break;
        }
        talking = st == St.OPEN && silent == 0;
        return out;
    }

    static short[] join(Iterable<short[]> l) {
        int n = 0;
        for (short[] a : l) n += a.length;
        short[] out = new short[n];
        n = 0;
        for (short[] a : l) { System.arraycopy(a, 0, out, n, a.length); n += a.length; }
        return out;
    }
}
