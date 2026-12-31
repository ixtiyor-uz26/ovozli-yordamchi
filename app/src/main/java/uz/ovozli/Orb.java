package uz.ovozli;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Suhbat paytida har qanday ilova ustida, ekran pastida turadigan jonli shar. Bossa, suhbat tugaydi. */
class Orb {

    private final Context ctx;
    private final Runnable onTap;
    private LinearLayout box;
    private TextView label;

    Orb(Context c, Runnable onTap) { ctx = c; this.onTap = onTap; }

    void show() {
        if (box != null || !Settings.canDrawOverlays(ctx)) return;
        float d = ctx.getResources().getDisplayMetrics().density;
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView t = new TextView(ctx);
        t.setTextColor(Color.WHITE);
        t.setTextSize(15);
        t.setMaxLines(3);
        t.setMaxWidth((int) (300 * d));
        t.setGravity(Gravity.CENTER);
        t.setPadding((int) (16 * d), (int) (8 * d), (int) (16 * d), (int) (8 * d));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xD9101418);
        bg.setCornerRadius(18 * d);
        t.setBackground(bg);
        t.setVisibility(View.GONE);
        l.addView(t, new LinearLayout.LayoutParams(-2, -2));
        l.addView(new Ball(ctx), new LinearLayout.LayoutParams((int) (110 * d), (int) (110 * d)));
        l.setOnClickListener(v -> onTap.run());

        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-2, -2,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        p.y = (int) (24 * d);
        try {
            ctx.getSystemService(WindowManager.class).addView(l, p);
            box = l;
            label = t;
        } catch (Exception ignored) { }
    }

    void text(String s) {
        if (label == null) return;
        label.setText(s);
        label.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    void hide() {
        if (box == null) return;
        try { ctx.getSystemService(WindowManager.class).removeView(box); } catch (Exception ignored) { }
        box = null;
        label = null;
    }

    private static class Ball extends View {
        private static final int[] COLORS = {0xFF19E3B1, 0xFF2F7BFF, 0xFFFFB02E};
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float smooth = 0f;

        Ball(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas c) {
            float t = (System.nanoTime() / 1_000_000 % 1_000_000) / 1000f;
            float target = GeminiSession.speaking ? 0.45f + 0.35f * (float) Math.abs(Math.sin(t * 7)) : GeminiSession.level;
            smooth += (target - smooth) * 0.18f;
            float w = getWidth(), mid = w / 2, r = w * (0.24f + 0.12f * smooth);
            paint.setShader(new RadialGradient(mid, mid, r * 1.35f, new int[]{0xE6101418, 0xCC101418, 0x00101418},
                    new float[]{0f, 0.75f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(mid, mid, r * 1.35f, paint);
            for (int i = 0; i < 3; i++) {
                double a = t * (1.1 + 0.4 * i) + i * 2.09;
                float x = mid + (float) Math.cos(a) * r * 0.38f, y = mid + (float) Math.sin(a) * r * 0.38f;
                int col = COLORS[i];
                paint.setShader(new RadialGradient(x, y, r, new int[]{col, (col & 0xFFFFFF) | 0x66000000, col & 0xFFFFFF},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                c.drawCircle(x, y, r, paint);
            }
            postInvalidateOnAnimation();
        }
    }
}
