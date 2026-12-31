package uz.ovozli;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/** Ovoz egasini taniydi (CAM++ modeli). Hammasi telefonning o'zida, hech qayerga yuborilmaydi. */
class SpeakerId {
    static final String KEY_PRINT = "voice_print";
    static final String KEY_ONLY_ME = "only_me";
    static volatile float lastScore = -1f;

    private static SpeakerId instance;
    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession model;

    private SpeakerId(Context c) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(29_000_000);
        try (InputStream in = c.getAssets().open("speaker.onnx")) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        try (OrtSession.SessionOptions o = new OrtSession.SessionOptions()) {
            o.setIntraOpNumThreads(2);
            model = env.createSession(out.toByteArray(), o);
        }
    }

    static synchronized SpeakerId get(Context c) throws Exception {
        if (instance == null) instance = new SpeakerId(c.getApplicationContext());
        return instance;
    }

    /** Yoqilgan va ovoz o'rgatilgan bo'lsa namunani qaytaradi, aks holda null. */
    static float[] owner(Context c) {
        android.content.SharedPreferences sp = c.getSharedPreferences(Actions.PREFS, Context.MODE_PRIVATE);
        String s = sp.getString(KEY_PRINT, "");
        if (s.isEmpty() || !sp.getBoolean(KEY_ONLY_ME, true)) return null;
        String[] p = s.split(",");
        float[] v = new float[p.length];
        for (int i = 0; i < p.length; i++) v[i] = Float.parseFloat(p[i]);
        return v;
    }

    synchronized float[] embed(short[] pcm) throws Exception {
        float[] x = new float[pcm.length];
        for (int i = 0; i < x.length; i++) x[i] = pcm[i] / 32768f;
        float[][] f = Fbank.compute(x);
        if (f.length < 20) throw new Exception("juda qisqa");
        FloatBuffer fb = FloatBuffer.allocate(f.length * Fbank.BINS);
        for (float[] r : f) fb.put(r);
        fb.flip();
        try (OnnxTensor t = OnnxTensor.createTensor(env, fb, new long[]{1, f.length, Fbank.BINS});
             OrtSession.Result r = model.run(Collections.singletonMap(model.getInputNames().iterator().next(), t))) {
            float[] v = ((float[][]) r.get(0).getValue())[0].clone();
            return unit(v);
        }
    }

    float score(float[] owner, short[] pcm) {
        try { return lastScore = dot(owner, embed(pcm)); }
        catch (Exception e) { return lastScore = 0f; }
    }

    /** O'qilgan matndan ovoz namunasi. Yaroqsiz bo'lsa, xabar bilan xato beradi. */
    String enroll(List<short[]> chunks) throws Exception {
        float noise = Float.MAX_VALUE;
        for (short[] c : chunks) noise = Math.min(noise, Math.max(8f, VoiceGate.rms(c)));
        Gain g = new Gain(100);
        List<short[]> voiced = new ArrayList<>();
        for (short[] c : chunks) {
            short[] loud = g.apply(c);
            if (VoiceGate.rms(c) > noise * 2.2f) voiced.add(loud);
        }
        if (voiced.size() < 60) throw new Exception("Ovoz kam eshitildi. Telefonni yaqinroq tutib, matnni oxirigacha o'qing.");
        List<float[]> es = new ArrayList<>();
        for (int i = 0; i + 20 <= voiced.size(); i += 20) es.add(embed(VoiceGate.join(voiced.subList(i, i + 20))));
        float[] mean = new float[es.get(0).length];
        for (float[] e : es) for (int i = 0; i < mean.length; i++) mean[i] += e[i];
        unit(mean);
        for (float[] e : es) if (dot(mean, e) < 0.45f) throw new Exception("Shovqin yoki boshqa odam ovozi aralashdi. Jimroq joyda qayta urining.");
        StringBuilder sb = new StringBuilder();
        for (float v : mean) sb.append(sb.length() > 0 ? "," : "").append(v);
        return sb.toString();
    }

    private static float[] unit(float[] v) {
        double n = 0;
        for (float a : v) n += a * a;
        n = Math.sqrt(n) + 1e-9;
        for (int i = 0; i < v.length; i++) v[i] /= (float) n;
        return v;
    }

    private static float dot(float[] a, float[] b) {
        float s = 0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) s += a[i] * b[i];
        return s;
    }
}
