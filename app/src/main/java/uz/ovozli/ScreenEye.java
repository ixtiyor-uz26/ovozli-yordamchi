package uz.ovozli;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/** Suhbat davomida, faqat so'ralganda ekrandan bitta rasm oladi. Rasm saqlanmaydi. */
class ScreenEye {

    interface Got { void on(byte[] jpeg, String error); }

    private final Context ctx;
    private final Runnable beforeProjection;   // xizmat turini "ekran" qilib yangilash
    private final Handler ui = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private int w, h, dpi;
    private boolean busy = false;

    ScreenEye(Context c, Runnable beforeProjection) { ctx = c; this.beforeProjection = beforeProjection; }

    void look(Got got) {
        if (busy) { got.on(null, "Bajarilmadi: oldingi so'rov tugamagan."); return; }
        busy = true;
        final boolean[] done = {false};
        Got once = (j, e) -> { if (!done[0]) { done[0] = true; busy = false; got.on(j, e); } };
        if (projection != null) { ui.postDelayed(() -> shoot(once), 250); return; }

        ScreenAskActivity.answer = (code, data) -> {
            if (done[0]) return;
            if (code != Activity.RESULT_OK || data == null) { once.on(null, "Bajarilmadi: foydalanuvchi ekranni ko'rsatishga ruxsat bermadi."); return; }
            try {
                beforeProjection.run();
                open(code, data);
                ui.postDelayed(() -> shoot(once), 900);     // ruxsat oynasi yopilishini kutamiz
            } catch (Exception e) {
                close();
                once.on(null, "Bajarilmadi: ekranni olib bo'lmadi (" + e.getMessage() + ").");
            }
        };
        ui.postDelayed(() -> { if (!done[0]) { ScreenAskActivity.answer = null; once.on(null, "Bajarilmadi: ruxsat berilmadi."); } }, 40000);
        try {
            ctx.startActivity(new Intent(ctx, ScreenAskActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (Exception e) { once.on(null, "Bajarilmadi: ruxsat oynasi ochilmadi."); }
    }

    private void open(int code, Intent data) {
        DisplayMetrics m = new DisplayMetrics();
        ctx.getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(m);
        float k = Math.min(1f, 1600f / Math.max(m.widthPixels, m.heightPixels));
        w = Math.round(m.widthPixels * k) / 2 * 2;
        h = Math.round(m.heightPixels * k) / 2 * 2;
        dpi = m.densityDpi;
        projection = ctx.getSystemService(MediaProjectionManager.class).getMediaProjection(code, data);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { close(); }
        }, ui);
        // Yuza ulanmagan: so'ralmaguncha hech qanday kadr olinmaydi
        display = projection.createVirtualDisplay("jarvis", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, ui);
    }

    private void shoot(Got got) {
        if (display == null) { got.on(null, "Bajarilmadi: ekran ruxsati to'xtagan, qaytadan so'ra."); return; }
        ImageReader r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        final boolean[] done = {false};
        Runnable end = () -> {
            done[0] = true;
            if (display != null) display.setSurface(null);
            r.close();
        };
        r.setOnImageAvailableListener(x -> {
            if (done[0]) return;
            byte[] jpeg = null;
            try (Image img = x.acquireLatestImage()) {
                if (img == null) return;
                Image.Plane p = img.getPlanes()[0];
                ByteBuffer buf = p.getBuffer();
                int row = p.getRowStride() / p.getPixelStride();
                Bitmap full = Bitmap.createBitmap(row, h, Bitmap.Config.ARGB_8888);
                full.copyPixelsFromBuffer(buf);
                Bitmap cut = Bitmap.createBitmap(full, 0, 0, w, h);
                if (!black(cut)) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    cut.compress(Bitmap.CompressFormat.JPEG, 80, out);
                    jpeg = out.toByteArray();
                }
            } catch (Exception ignored) { }
            end.run();
            got.on(jpeg, jpeg == null ? "Bajarilmadi: ekran qora chiqdi. Bu ilova ekranini himoyalagan." : null);
        }, ui);
        ui.postDelayed(() -> { if (!done[0]) { end.run(); got.on(null, "Bajarilmadi: ekrandan rasm kelmadi."); } }, 3000);
        display.setSurface(r.getSurface());
    }

    private static boolean black(Bitmap b) {
        int dark = 0, all = 0;
        // Yuqoridagi holat qatorini hisobga olmaymiz
        for (int y = b.getHeight() / 10; y < b.getHeight() * 9 / 10; y += 12)
            for (int x = 0; x < b.getWidth(); x += 12) { all++; if ((b.getPixel(x, y) & 0xFFFFFF) == 0) dark++; }
        return dark == all;
    }

    void close() {
        VirtualDisplay d = display;
        MediaProjection p = projection;
        display = null;
        projection = null;
        if (d != null) d.release();
        if (p != null) p.stop();
    }
}
