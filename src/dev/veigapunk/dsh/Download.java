package dev.veigapunk.dsh;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.URLUtil;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;

/**
 * Saves a file the page offers to the phone's Downloads folder.
 * The page itself reads the file, since only it can open its blob: addresses and holds the sign-in cookie.
 * Its result is polled, because a Java object given to the page would also be reachable from previews of agent-made HTML.
 */
final class Download {
    /** Android does not report the name on a download link, so note it when the page clicks one. */
    static final String REMEMBER_NAME = "(() => { const click = HTMLAnchorElement.prototype.click;"
            + "HTMLAnchorElement.prototype.click = function () { window.__dshName = this.download; return click.call(this) };"
            + "addEventListener('click', (e) => { const a = e.target.closest?.('a[download]');"
            + "if (a) window.__dshName = a.download }, true) })()";

    private final Activity activity;
    private final WebView web;
    private final String url, disposition, type;
    private int waits;

    Download(Activity activity, WebView web, String url, String disposition, String type) {
        this.activity = activity;
        this.web = web;
        this.url = url;
        this.disposition = disposition;
        this.type = type;
    }

    void start() {
        web.evaluateJavascript("window.__dshFile = null; (async () => { const name = window.__dshName; try {"
                + "const response = await fetch(" + JSONObject.quote(url) + "); if (!response.ok) throw 0;"
                + "const reader = new FileReader(); reader.readAsDataURL(await response.blob());"
                + "await new Promise((done, failed) => { reader.onload = done; reader.onerror = failed });"
                + "window.__dshFile = { name, data: reader.result.slice(reader.result.indexOf(',') + 1) }"
                + "} catch { window.__dshFile = {} } })()", ignored -> poll());
    }

    private void poll() {
        web.evaluateJavascript("(() => { const f = window.__dshFile; if (f) window.__dshFile = window.__dshName = null;"
                + "return f })()", result -> {
            if (result == null || result.equals("null")) {
                if (++waits < 1200) web.postDelayed(this::poll, 100);
                else say("The download took too long");
                return;
            }
            new Thread(() -> save(result), "download").start();
        });
    }

    private void save(String result) {
        try {
            JSONObject file = (JSONObject) new JSONTokener(result).nextValue();
            if (!file.has("data")) throw new IOException("the page could not read it");
            String name = file.optString("name");
            if (name.isEmpty()) name = URLUtil.guessFileName(url, disposition, type);
            name = name.replaceAll("[/\\\\:*?\"<>|\\p{Cntrl}]", "_");
            byte[] data = Base64.decode(file.getString("data"), Base64.DEFAULT);
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver resolver = activity.getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                Uri target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (target == null) throw new IOException("Downloads is not available");
                try (OutputStream out = resolver.openOutputStream(target)) {
                    out.write(data);
                }
                say("Saved " + name + " to Downloads");
            } else {
                File target = new File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name);
                Files.write(target.toPath(), data);
                say("Saved to " + target);
            }
        } catch (Exception e) {
            say("Could not save the file: " + e.getMessage());
        }
    }

    private void say(String text) {
        activity.runOnUiThread(() -> Toast.makeText(activity, text, Toast.LENGTH_LONG).show());
    }
}
