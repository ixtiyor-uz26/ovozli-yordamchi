package uz.ovozli;

/** Past gapirilganda ovozni avtomatik kuchaytiradi (16 baravargacha), baland ovozni buzmaydi. */
class Gain {
    private static final float TARGET = 10000f, MAX = 16f;
    private final float decay;
    private float env = 0f, last = 1f;

    Gain(int chunkMs) { decay = (float) Math.pow(0.5, chunkMs / 1500.0); }

    short[] apply(short[] in) {
        int peak = 1;
        for (short s : in) peak = Math.max(peak, Math.abs((int) s));
        env = Math.max(peak, env * decay);
        float g = Math.max(1f, Math.min(MAX, TARGET / env));
        short[] out = new short[in.length];
        int ramp = Math.min(160, in.length);
        for (int i = 0; i < in.length; i++) {
            float k = i < ramp ? last + (g - last) * i / ramp : g;
            out[i] = (short) Math.max(-32768, Math.min(32767, in[i] * k));
        }
        last = g;
        return out;
    }
}
