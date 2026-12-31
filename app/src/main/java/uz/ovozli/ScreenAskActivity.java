package uz.ovozli;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;

/** Ko'rinmas oyna: Android'ning "ekranni ko'rsatishga ruxsat" so'rovini chiqaradi. */
public class ScreenAskActivity extends Activity {

    interface Answer { void on(int code, Intent data); }
    static Answer answer;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null) return;
        MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
        Intent i = Build.VERSION.SDK_INT >= 34
                ? m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : m.createScreenCaptureIntent();
        try { startActivityForResult(i, 1); }
        catch (Exception e) { reply(RESULT_CANCELED, null); }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        reply(res, data);
    }

    private void reply(int code, Intent data) {
        Answer a = answer;
        answer = null;
        if (a != null) a.on(code, data);
        finish();
    }
}
