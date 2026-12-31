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
    private float noise = 60f;
    private int voiced, silent, tail, sinceOwner = 10000;
    boolean denied;      // oxirgi gap begonaniki bo'ldi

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
        boolean speech = r > Math.max(noise * 2.2f, 20f);
        noise = r < noise ? noise * 0.6f + r * 0.4f : Math.min(noise * 1.01f, 3000f);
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
                boolean ended = silent >= 5;
                if (ended && voiced < 3) { st = St.IDLE; break; }     // taqillash, shovqin
                if (ended || (speech && (voiced == 10 || voiced == 20))) {
                    boolean brief = voiced < 10 && sinceOwner < 200;
                    if (judge.score(join(pending)) >= (brief ? SHORT : STRICT)) {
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
                out.add(loud);
                sinceOwner = 0;
                if (silent >= 8) { st = St.IDLE; tail = 15; }
                break;
            case DENIED:
                if (silent >= 8) st = St.IDLE;
                break;
        }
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
