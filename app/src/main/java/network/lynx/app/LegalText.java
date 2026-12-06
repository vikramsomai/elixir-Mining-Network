package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.RawRes;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Loads the bundled Terms / Privacy HTML (res/raw), kept in sync with docs/legal/. */
final class LegalText {
    private LegalText() {}

    @NonNull
    static String read(@NonNull Context context, @RawRes int resId) {
        try (InputStream in = context.getResources().openRawResource(resId)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            Log.e("LegalText", "Could not load legal text", e);
            return "Please contact lynxnetwork12@gmail.com for our Terms and Privacy Policy.";
        }
    }
}
