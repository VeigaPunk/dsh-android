package dev.veigapunk.dsh;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.URLUtil;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicInteger;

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

    private static final AtomicInteger NEXT_ID = new AtomicInteger();
    private static final long TIMEOUT_MS = 120000;

    private final Activity activity;
    private final WebView web;
    private final String url, disposition, type;
    private final int id = NEXT_ID.incrementAndGet();
    private final String slotJs, readJs, cancelJs;

    private OutputStream out;
    private Uri target;
    private File fileTarget, partialFile;
    private String name;
    private boolean publicFile, stopped, finished;
    private long lastProgress = SystemClock.uptimeMillis();

    Download(Activity activity, WebView web, String url, String disposition, String type) {
        this.activity = activity;
        this.web = web;
        this.url = url;
        this.disposition = disposition;
        this.type = type;
        slotJs = "window.__dshDownloads[" + id + "]";
        readJs = "(() => { const all = window.__dshDownloads || {}, s = all[" + id + "];"
                + "if (!s || (s.data === null && !s.done)) return null;"
                + "const r = { name: s.name, data: s.data, done: s.done, error: s.error }; s.data = null;"
                + "if (s.done) { s.cancelled = true; delete all[" + id + "]; } return r })()";
        cancelJs = "(() => { const s = " + slotJs + "; if (s) { s.cancelled = true; delete " + slotJs + " } })()";
    }

    void start() {
        try {
            web.evaluateJavascript("(() => { window.__dshDownloads = window.__dshDownloads || {};"
                    + "const name = window.__dshName || ''; window.__dshName = '';"
                    + "const slot = " + slotJs + " = { name: name, data: null, done: false, error: null, cancelled: false };"
                    + "(async () => { try {"
                    + "const response = await fetch(" + JSONObject.quote(url) + ");"
                    + "if (!response.ok || !response.body) throw new Error('HTTP ' + response.status);"
                    + "const reader = response.body.getReader();"
                    + "for (;;) { const part = await reader.read(); if (part.done) break;"
                    + "const bytes = part.value; let text = '';"
                    + "for (let at = 0; at < bytes.length; at += 32768)"
                    + "text += String.fromCharCode.apply(null, bytes.subarray(at, at + 32768));"
                    + "while (slot.data !== null && !slot.cancelled) await new Promise(done => setTimeout(done, 25));"
                    + "if (slot.cancelled) { await reader.cancel(); return }"
                    + "slot.data = btoa(text); }"
                    + "while (slot.data !== null && !slot.cancelled) await new Promise(done => setTimeout(done, 25));"
                    + "slot.done = true;"
                    + "} catch (e) { slot.error = String(e && e.message || e); slot.done = true } })() })()",
                    ignored -> poll());
        } catch (RuntimeException e) {
            abort("Could not save the file: " + e.getMessage());
        }
    }

    private void poll() {
        if (stopped || finished) return;
        try {
            web.evaluateJavascript(readJs, result -> {
                if (stopped || finished) return;
                if (result == null || result.equals("null")) {
                    if (SystemClock.uptimeMillis() - lastProgress < TIMEOUT_MS) web.postDelayed(this::poll, 25);
                    else abort("The download took too long");
                    return;
                }
                new Thread(() -> receive(result), "download").start();
            });
        } catch (RuntimeException e) {
            stop();
        }
    }

    private synchronized void receive(String result) {
        if (stopped || finished) return;
        try {
            JSONObject slot = (JSONObject) new JSONTokener(result).nextValue();
            if (!slot.isNull("error") && !slot.optString("error").isEmpty())
                throw new IOException("the page could not read it");
            String found = slot.optString("name");
            if (name == null && !found.isEmpty()) name = clean(found);
            if (!slot.isNull("data")) {
                if (out == null) open();
                out.write(Base64.decode(slot.getString("data"), Base64.DEFAULT));
                lastProgress = SystemClock.uptimeMillis();
            }
            if (slot.optBoolean("done")) complete();
            else web.post(this::poll);
        } catch (Exception e) {
            abort("Could not save the file: " + e.getMessage());
        }
    }

    private void open() throws IOException {
        String chosen = name != null && !name.isEmpty() ? name : URLUtil.guessFileName(url, disposition, type);
        chosen = clean(chosen);
        if (chosen.isEmpty() || chosen.equals(".") || chosen.equals("..")) chosen = "download";
        name = chosen;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver resolver = activity.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (target == null) throw new IOException("Downloads is not available");
            out = resolver.openOutputStream(target);
            if (out == null) throw new IOException("Downloads is not available");
        } else {
            boolean allowed = activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
            File folder = allowed ? Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    : activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (folder == null) throw new IOException("Storage is not available");
            folder.mkdirs();
            publicFile = allowed;
            fileTarget = new File(folder, name);
            partialFile = new File(folder, ".dsh-" + id + ".part");
            out = new FileOutputStream(partialFile);
        }
    }

    private void complete() throws Exception {
        if (out == null) open();
        closeOut();
        if (target != null) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            activity.getContentResolver().update(target, values, null, null);
            target = null;
            finished = true;
            say("Saved " + name + " to Downloads");
        } else {
            File saved = fileTarget;
            if (partialFile == null || !partialFile.renameTo(saved))
                throw new IOException("Could not finish saving the file");
            partialFile = null;
            fileTarget = null;
            finished = true;
            if (publicFile) MediaScannerConnection.scanFile(activity, new String[] {saved.getPath()}, null, null);
            say(publicFile ? "Saved " + name + " to Downloads" : "Saved " + name + " to app storage");
        }
    }

    private void closeOut() throws IOException {
        OutputStream open = out;
        out = null;
        if (open != null) open.close();
    }

    /** Stops polling and removes an unfinished download, including from WebView teardown. */
    synchronized void stop() {
        if (stopped || finished) return;
        stopped = true;
        discard();
        cancelSlot();
    }

    private void abort(String message) {
        synchronized (this) {
            if (stopped || finished) return;
            stopped = true;
            discard();
            cancelSlot();
        }
        say(message);
    }

    private void discard() {
        try {
            closeOut();
        } catch (IOException ignored) {
        }
        if (target != null) {
            try {
                activity.getContentResolver().delete(target, null, null);
            } catch (RuntimeException ignored) {
            }
            target = null;
        }
        if (partialFile != null) {
            partialFile.delete();
            partialFile = null;
        }
        fileTarget = null;
    }

    private void cancelSlot() {
        try {
            web.evaluateJavascript(cancelJs, null);
        } catch (RuntimeException ignored) {
            // The page is already gone.
        }
    }

    private static String clean(String name) {
        return name.replaceAll("[/\\\\:*?\"<>|\\p{Cntrl}]", "_");
    }

    private void say(String text) {
        activity.runOnUiThread(() -> Toast.makeText(activity, text, Toast.LENGTH_LONG).show());
    }
}
