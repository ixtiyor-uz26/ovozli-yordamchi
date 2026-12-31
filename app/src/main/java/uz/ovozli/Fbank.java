package uz.ovozli;

/** Kaldi uslubidagi 80 o'lchamli log-mel belgilar (16 kHz, 25/10 ms). Android'ga bog'liq emas. */
class Fbank {
    static final int BINS = 80;
    private static final int LEN = 400, HOP = 160, N = 512;
    private static final float[] WIN = new float[LEN];
    private static final float[][] MEL = new float[BINS][N / 2];

    static {
        for (int i = 0; i < LEN; i++)
            WIN[i] = (float) Math.pow(0.5 - 0.5 * Math.cos(2 * Math.PI * i / (LEN - 1)), 0.85);
        double lo = mel(20), step = (mel(8000) - lo) / (BINS + 1);
        for (int b = 0; b < BINS; b++) {
            double l = lo + b * step, c = l + step, r = c + step;
            for (int k = 0; k < N / 2; k++) {
                double m = mel(k * 16000.0 / N);
                if (m > l && m < r) MEL[b][k] = (float) (m <= c ? (m - l) / (c - l) : (r - m) / (r - c));
            }
        }
    }

    private static double mel(double f) { return 1127 * Math.log(1 + f / 700); }

    /** x: -1..1 oralig'idagi tovush. Natija: [kadr][80], har bir ustun o'rtachasi ayirilgan. */
    static float[][] compute(float[] x) {
        int t = x.length < LEN ? 0 : 1 + (x.length - LEN) / HOP;
        float[][] out = new float[t][BINS];
        double[] re = new double[N], im = new double[N];
        for (int f = 0; f < t; f++) {
            java.util.Arrays.fill(re, 0);
            java.util.Arrays.fill(im, 0);
            double mean = 0;
            for (int i = 0; i < LEN; i++) mean += x[f * HOP + i];
            mean /= LEN;
            for (int i = LEN - 1; i >= 0; i--) {
                double cur = x[f * HOP + i] - mean, prev = x[f * HOP + Math.max(0, i - 1)] - mean;
                re[i] = (cur - 0.97 * prev) * WIN[i];
            }
            fft(re, im);
            for (int b = 0; b < BINS; b++) {
                double e = 0;
                for (int k = 0; k < N / 2; k++) if (MEL[b][k] != 0) e += MEL[b][k] * (re[k] * re[k] + im[k] * im[k]);
                out[f][b] = (float) Math.log(Math.max(e, 1.1920929e-7));
            }
        }
        for (int b = 0; b < BINS && t > 0; b++) {
            double s = 0;
            for (float[] r : out) s += r[b];
            s /= t;
            for (float[] r : out) r[b] -= (float) s;
        }
        return out;
    }

    private static void fft(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double a = re[i]; re[i] = re[j]; re[j] = a;
                a = im[i]; im[i] = im[j]; im[j] = a;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len;
            for (int k = 0; k < len / 2; k++) {
                double wr = Math.cos(ang * k), wi = Math.sin(ang * k);
                for (int i = k; i < n; i += len) {
                    int j = i + len / 2;
                    double xr = re[j] * wr - im[j] * wi, xi = re[j] * wi + im[j] * wr;
                    re[j] = re[i] - xr; im[j] = im[i] - xi;
                    re[i] += xr; im[i] += xi;
                }
            }
        }
    }
}
