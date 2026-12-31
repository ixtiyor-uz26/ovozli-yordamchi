package uz.ovozli;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Collections;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/** "Hey Jarvis" so'zini telefonning o'zida, internetsiz taniydi (openWakeWord modellari). */
class WakeWord implements AutoCloseable {

    static final int CHUNK = 1280;                 // 80 ms, 16 kHz
    private static final int RAW = CHUNK + 480;    // melspektrogramma uchun oldingi 30 ms ham kerak
    private static final int MEL_ROWS = 76, MEL_COLS = 32, EMB_ROWS = 16, EMB_COLS = 96;

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession mel, emb, wake;
    private final float[] raw = new float[RAW];
    private final float[] melBuf = new float[MEL_ROWS * MEL_COLS];
    private final float[] embBuf = new float[EMB_ROWS * EMB_COLS];
    private int warm;

    WakeWord(Context c) throws Exception {
        mel = load(c, "melspectrogram.onnx");
        emb = load(c, "embedding_model.onnx");
        wake = load(c, "hey_jarvis_v0.1.onnx");
        reset();
    }

    private OrtSession load(Context c, String name) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = c.getAssets().open(name)) {
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        try (OrtSession.SessionOptions o = new OrtSession.SessionOptions()) {
            o.setIntraOpNumThreads(1);
            o.setInterOpNumThreads(1);
            return env.createSession(out.toByteArray(), o);
        }
    }

    void reset() {
        Arrays.fill(raw, 0f);
        Arrays.fill(melBuf, 1f);
        Arrays.fill(embBuf, 0f);
        warm = 0;
    }

    /** 1280 ta namuna beriladi, 0..1 ehtimollik qaytadi. */
    float feed(short[] pcm) throws Exception {
        System.arraycopy(raw, CHUNK, raw, 0, RAW - CHUNK);
        for (int i = 0; i < CHUNK; i++) raw[RAW - CHUNK + i] = pcm[i];

        float[] m = run(mel, raw, 1, RAW);
        for (int i = 0; i < m.length; i++) m[i] = m[i] / 10f + 2f;
        push(melBuf, m);
        push(embBuf, run(emb, melBuf, 1, MEL_ROWS, MEL_COLS, 1));
        float p = run(wake, embBuf, 1, EMB_ROWS, EMB_COLS)[0];
        return ++warm > EMB_ROWS ? p : 0f;
    }

    private static void push(float[] buf, float[] add) {
        int n = Math.min(add.length, buf.length);
        System.arraycopy(buf, n, buf, 0, buf.length - n);
        System.arraycopy(add, add.length - n, buf, buf.length - n, n);
    }

    private float[] run(OrtSession s, float[] data, long... shape) throws Exception {
        String in = s.getInputNames().iterator().next();
        try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape);
             OrtSession.Result r = s.run(Collections.singletonMap(in, t))) {
            FloatBuffer fb = ((OnnxTensor) r.get(0)).getFloatBuffer();
            float[] out = new float[fb.remaining()];
            fb.get(out);
            return out;
        }
    }

    @Override
    public void close() throws Exception {
        mel.close();
        emb.close();
        wake.close();
    }
}
