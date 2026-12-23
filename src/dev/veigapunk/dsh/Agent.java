package dev.veigapunk.dsh;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Runs `dsh web` as a child process and keeps it alive while the app is in the background. */
public final class Agent extends Service {
    static final String STOP = "stop";
    private static final String READY = "dsh web: http://";
    /** Printed by our DSH plugin, harness/android.mjs: how many agents are working. */
    private static final String BUSY = "@android busy ";
    private static final int PORT = 13080;

    /** Set on the main thread. At most one of url and error is non-null; both are null while starting. */
    static String url, error;
    static boolean unpacking;
    static Runnable listener;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Process process;
    private boolean started, stopped;

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(1, notification());
        if (!started) launch();
        started = true;
        return START_NOT_STICKY;
    }

    private void launch() {
        update(null, null);
        new Thread(() -> {
            try {
                Process started = start();
                main.post(() -> {
                    if (stopped) started.destroy();
                    else process = started;
                });
                watch(started);
            } catch (Exception e) {
                main.post(() -> fail(e.toString()));
            }
        }, "agent").start();
    }

    private Process start() throws Exception {
        File files = getFilesDir(), bin = new File(files, "bin"), home = new File(files, "home");
        File tmp = new File(getCacheDir(), "tmp");
        bin.mkdirs();
        home.mkdirs();
        delete(tmp);
        tmp.mkdirs();
        File root = harness(files);

        // The executables ship as native libraries, so Android itself unpacks and verifies them.
        // Their folder changes with every update, so the links are renewed on every start.
        String lib = getApplicationInfo().nativeLibraryDir;
        for (String name : new String[] {"node", "bash", "git", "rg"}) link(lib + "/lib" + name + ".so", bin, name);
        // Git starts its other half by these names when it clones from a folder on the phone.
        for (String name : new String[] {"git-upload-pack", "git-receive-pack"}) link(lib + "/libgit.so", bin, name);
        for (String name : getAssets().list("bin")) {
            File file = new File(bin, name);
            unpack("bin/" + name, file);
            file.setExecutable(true);
        }

        ProcessBuilder builder = new ProcessBuilder(bin + "/node", "--expose-internals",
                root + "/node_modules/@deepseek-ai/dsh/lib/bin.js", "web",
                "--patch", root + "/android.patch.yml", "--no-open", "--port", String.valueOf(port()));
        Map<String, String> env = builder.environment();
        env.put("HOME", home.getPath());
        env.put("TMPDIR", tmp.getPath());
        env.put("PATH", home + "/.local/bin:" + bin + ":" + env.get("PATH"));
        env.put("SHELL", bin + "/bash");
        env.put("LANG", "C.UTF-8");
        env.put("LD_PRELOAD", lib + "/libcompat.so");
        env.put("APP_BIN", bin.getPath());
        env.put("APP_ROOT", root.getPath());
        // DSH has no file sandbox for Android. The app's own Android sandbox takes that place: see the README.
        env.put("DSH_PERMISSION_MODE", "danger-full-access");
        env.put("NODE_COMPILE_CACHE", new File(getCacheDir(), "node").getPath());
        env.put("NPM_CONFIG_PREFIX", home + "/.local");
        env.put("NPM_CONFIG_UPDATE_NOTIFIER", "false");
        env.put("GIT_EXEC_PATH", bin.getPath());
        env.put("GIT_TEMPLATE_DIR", "");
        env.put("GIT_CONFIG_SYSTEM", bin + "/gitconfig");
        return builder.directory(home).redirectErrorStream(true).start();
    }

    /** DSH is thousands of files, which Node needs on disk. They are unpacked once after an install or update. */
    private File harness(File files) throws Exception {
        long installed = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
        File root = new File(files, "dsh-" + installed);
        if (root.exists()) return root;
        main.post(() -> {
            unpacking = true;
            update(url, error);
        });
        for (File old : files.listFiles((dir, name) -> name.startsWith("dsh-"))) delete(old);
        File partial = new File(files, "dsh-partial");
        try (InputStream in = new BufferedInputStream(getAssets().open("dsh.tar"), 1 << 16)) {
            untar(in, partial);
        }
        if (!partial.renameTo(root)) throw new IOException("Could not finish unpacking DSH");
        main.post(() -> {
            unpacking = false;
            update(url, error);
        });
        return root;
    }

    /** Reads the plain ustar archive that harness/pack.sh writes: files and folders only. */
    private static void untar(InputStream in, File root) throws IOException {
        byte[] header = new byte[512], buffer = new byte[1 << 16];
        Set<File> made = new HashSet<>();
        while (fill(in, header, 512) && header[0] != 0) {
            String name = text(header, 0, 100), prefix = text(header, 345, 155);
            int size = Integer.parseInt(text(header, 124, 12).trim(), 8);
            File file = new File(root, prefix.isEmpty() ? name : prefix + "/" + name);
            if (header[156] == '5') continue;
            if (made.add(file.getParentFile())) file.getParentFile().mkdirs();
            try (OutputStream out = new FileOutputStream(file)) {
                for (int left = size; left > 0; ) {
                    int count = Math.min(left, buffer.length);
                    if (!fill(in, buffer, count)) throw new IOException("DSH archive is cut short");
                    out.write(buffer, 0, count);
                    left -= count;
                }
            }
            fill(in, header, (512 - size % 512) % 512);
        }
    }

    private static boolean fill(InputStream in, byte[] into, int count) throws IOException {
        for (int at = 0; at < count; ) {
            int read = in.read(into, at, count - at);
            if (read < 0) return false;
            at += read;
        }
        return true;
    }

    private static String text(byte[] from, int at, int length) {
        int end = at;
        while (end < at + length && from[end] != 0) end++;
        return new String(from, at, end - at, StandardCharsets.UTF_8);
    }

    private static void delete(File file) {
        if (!Files.isSymbolicLink(file.toPath())) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) delete(child);
        }
        file.delete();
    }

    private static void link(String target, File folder, String name) throws ErrnoException {
        File link = new File(folder, name);
        link.delete();
        Os.symlink(target, link.getPath());
    }

    private void unpack(String asset, File file) throws IOException {
        try (InputStream in = getAssets().open(asset)) {
            Files.copy(in, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** The port is part of the web origin, which owns the saved settings, so prefer the same one. */
    private static int port() throws IOException {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        try (ServerSocket socket = new ServerSocket(PORT, 1, local)) {
            return socket.getLocalPort();
        } catch (IOException taken) {
            try (ServerSocket socket = new ServerSocket(0, 1, local)) {
                return socket.getLocalPort();
            }
        }
    }

    private void watch(Process running) {
        StringBuilder tail = new StringBuilder();
        // Keeps the processor awake while an agent is working, and only then, so an idle one costs no battery.
        PowerManager.WakeLock awake = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dsh:agent");
        awake.setReferenceCounted(false);
        try (BufferedReader out = new BufferedReader(new InputStreamReader(running.getInputStream()))) {
            for (String line; (line = out.readLine()) != null; ) {
                if (line.startsWith(BUSY)) {
                    if (line.equals(BUSY + "0")) awake.release();
                    else awake.acquire();
                    continue;
                }
                if (line.startsWith(READY)) {
                    // The address carries the sign-in token, so it stays out of the log.
                    String ready = line.substring(line.indexOf("http")).trim();
                    main.post(() -> {
                        if (process == running) update(ready, null);
                    });
                    continue;
                }
                Log.i("dsh", line);
                tail.append(line).append('\n');
                if (tail.length() > 4000) tail.delete(0, tail.length() - 4000);
            }
        } catch (IOException ignored) {
            // The stream closes when the process is destroyed.
        }
        awake.release();
        main.post(() -> {
            if (process == running) fail("DSH stopped.\n\n" + tail.toString().trim());
        });
    }

    private void fail(String message) {
        if (stopped) return;
        unpacking = false;
        update(null, message);
        stopForeground(true);
        stopSelf();
    }

    private static void update(String newUrl, String newError) {
        url = newUrl;
        error = newError;
        if (listener != null) listener.run();
    }

    private Notification notification() {
        NotificationChannel channel =
                new NotificationChannel("agent", "Agent running", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        int flags = PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, Main.class), flags);
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, Agent.class).setAction(STOP), flags);
        return new Notification.Builder(this, "agent")
                .setSmallIcon(R.drawable.status)
                .setContentTitle("DSH is running")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    @Override
    public void onDestroy() {
        stopped = true;
        Process running = process;
        process = null;
        if (running != null) running.destroy();
        if (error == null) update(null, "DSH is stopped.");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
