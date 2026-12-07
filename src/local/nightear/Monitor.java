package local.nightear;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

public final class Monitor extends Service {
    public static volatile String status = null;
    public static volatile String error;
    public static volatile String warning;
    public static final String ACTION_STOP = "local.nightear.STOP";
    public static final String EXTRA_STOP_AT = "stopAt";
    private static final String CHANNEL = "night_monitor";
    private static final String SESSIONS = "sessions.tsv";
    private static final String NOTES = "notes.tsv";
    private static final int RATE = 16000, FRAME = 320, FRAME_MS = 20, PRE = 25, MAX = 1500, HANG = 80;
    private static final long SESSION = 10L * 60 * 60 * 1000;
    private static final long RESERVE = 16L * 1024 * 1024;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Thread worker;
    private volatile boolean stopping;
    private long stopElapsed;
    private boolean destroyed;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopping = true;
            if (worker == null) stopSelf();
            else status = "正在停止";
            return START_NOT_STICKY;
        }
        if (worker != null) return START_NOT_STICKY;
        error = null;
        warning = null;
        stopping = false;
        long stopAt = intent.getLongExtra(EXTRA_STOP_AT, 0L);
        stopElapsed = stopAt > System.currentTimeMillis()
                ? SystemClock.elapsedRealtime() + (stopAt - System.currentTimeMillis()) : 0L;
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(CHANNEL, "夜间监听", NotificationManager.IMPORTANCE_LOW));
            int piFlags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
            Intent open = new Intent().setClassName(this, "local.nightear.MainActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent stop = PendingIntent.getService(this, 1,
                    new Intent(this, Monitor.class).setAction(ACTION_STOP), piFlags);
            Notification n = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("夜间声音监听")
                    .setContentText("麦克风正在使用，点按打开应用").setOngoing(true)
                    .setContentIntent(PendingIntent.getActivity(this, 0, open, piFlags))
                    .addAction(new Notification.Action.Builder(null, "停止", stop).build()).build();
            if (Build.VERSION.SDK_INT >= 30) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(1, n);
            status = "正在监听";
            worker = new Thread(this::runSession, "NightEar-capture");
            worker.start();
        } catch (RuntimeException e) {
            error = message(e);
            status = null;
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        destroyed = true;
        stopping = true;
        status = null;
        warning = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private static String message(Exception e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    private void runSession() {
        String failure = null;
        final Session session = new Session(System.currentTimeMillis());
        PowerManager.WakeLock lock = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NightEar:monitor");
        try {
            long end = SystemClock.elapsedRealtime() + SESSION;
            if (stopElapsed > 0 && stopElapsed < end) end = stopElapsed;
            lock.acquire(SESSION + 30000);
            File dir = new File(getFilesDir(), "clips");
            if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("无法创建录音目录");
            space(dir, 44 + MAX * FRAME * 2);
            capture(dir, end, session);
            if (!stopping && failure == null && stopElapsed > 0
                    && SystemClock.elapsedRealtime() >= stopElapsed - 200) session.reason = "auto_stop";
        } catch (IOException | RuntimeException e) {
            failure = message(e);
        } finally {
            if (lock.isHeld()) lock.release();
            session.end = System.currentTimeMillis();
            if (session.reason == null) {
                session.reason = failure != null ? "error:" + failure : (stopping ? "user_stop" : "timeout");
            }
            logSession(getFilesDir(), session);
            warning = null;
            final String result = failure;
            main.post(() -> {
                if (destroyed) return;
                error = result;
                status = null;
                warning = null;
                worker = null;
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            });
        }
    }

    private void capture(File dir, long end, Session session) throws IOException {
        int mono = AudioFormat.CHANNEL_IN_MONO, pcm = AudioFormat.ENCODING_PCM_16BIT;
        int min = AudioRecord.getMinBufferSize(RATE, mono, pcm);
        if (min <= 0) throw new IOException("麦克风不支持 16 kHz 单声道 PCM");
        AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, mono, pcm,
                Math.max(min, RATE));
        try {
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("麦克风初始化失败");
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("麦克风未启动");
            Segment s = new Segment(dir, session);
            short[] frame = new short[FRAME];
            int used = 0, window = 0, silent = 0;
            long last = SystemClock.elapsedRealtime();
            while (!stopping && SystemClock.elapsedRealtime() < end) {
                int n = rec.read(frame, used, FRAME - used, AudioRecord.READ_NON_BLOCKING);
                if (n < 0) throw new IOException("麦克风读取失败：" + n);
                if (n == 0) {
                    if (SystemClock.elapsedRealtime() - last > 5000) throw new IOException("麦克风无数据");
                    SystemClock.sleep(10);
                    continue;
                }
                last = SystemClock.elapsedRealtime();
                used += n;
                if (used == FRAME) {
                    s.accept(frame);
                    session.sampled++;
                    boolean zero = true;
                    for (short x : frame) { if (x != 0) { zero = false; break; } }
                    if (zero) { session.zero++; silent++; }
                    if (++window >= 50) {
                        warning = silent == window ? "最近 1 秒麦克风无输入，可能被系统静音" : null;
                        window = silent = 0;
                    }
                    used = 0;
                }
            }
            s.finish();
        } finally {
            try {
                if (rec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) rec.stop();
            } finally { rec.release(); }
        }
    }

    private static final class Segment {
        final File dir;
        final Session session;
        final short[][] ring = new short[PRE][FRAME];
        final byte[] audio = new byte[MAX * FRAME * 2];
        int head, history, hot, frames, quiet, active, low, pitched, noisy;
        double floor = 120, sum, sumSq;
        long stamp;
        Segment(File dir, Session session) { this.dir = dir; this.session = session; }

        void accept(short[] f) throws IOException {
            double energy = 0, mean = 0;
            int crossings = 0;
            for (short x : f) mean += x;
            mean /= FRAME;
            for (int i = 0; i < FRAME; i++) {
                double x = f[i] - mean;
                energy += x * x;
                if (i > 0 && (x >= 0) != (f[i-1] >= mean)) crossings++;
            }
            double rms = Math.sqrt(energy / FRAME);
            boolean loud = rms > Math.max(frames == 0 ? 180 : 130, floor * (frames == 0 ? 2.4 : 1.6));
            if (frames == 0) {
                hot = loud ? hot + 1 : 0;
                if (!loud) floor += (rms < floor ? 0.05 : 0.012) * (rms - floor);
                if (hot < 3) {
                    System.arraycopy(f, 0, ring[head], 0, FRAME);
                    head = (head + 1) % PRE;
                    history = Math.min(PRE, history + 1);
                    return;
                }
                space(dir, audio.length + 44);
                session.triggers++;
                stamp = System.currentTimeMillis() - (history + 1) * 20L;
                for (int i = 0; i < history; i++) append(ring[(head - history + PRE + i) % PRE]);
                history = head = hot = 0;
            }
            append(f);
            quiet = loud ? 0 : quiet + 1;
            if (loud) {
                active++;
                sum += rms;
                sumSq += rms * rms;
                double z = (double) crossings / FRAME;
                if (z < 0.055) low++;
                if (z > 0.20 && z < 0.48) noisy++;
                // 仅把具有明显周期的中低频帧计为浊音候选。
                if (z >= 0.045 && z < 0.20 && periodic(f, mean)) pitched++;
            }
            if (quiet >= HANG || frames >= MAX) finish();
        }

        void append(short[] f) {
            int p = frames++ * FRAME * 2;
            for (short x : f) { audio[p++] = (byte)x; audio[p++] = (byte)(x >> 8); }
        }

        void finish() throws IOException {
            if (frames == 0) return;
            if (active >= 5) {
                double cv = Math.sqrt(Math.max(0, active * sumSq / (sum * sum) - 1));
                String label = "other";
                // 磨牙优先判定：高频宽带噪声，与鼾声（低频）、人声（浊音）的过零率区间不重叠。
                if (active >= 12 && noisy > active * 0.72 && cv > 0.18 && cv < 0.80) label = "grind";
                else if (active >= 20 && low > active * 0.85 && cv > 0.28) label = "snore";
                else if (active >= 20 && pitched > active * 0.65 && cv > 0.25) label = "voice";
                long used = save(dir, stamp, label, audio, frames * FRAME * 2);
                note(dir, used, label, active, low, pitched, noisy, cv);
                session.saved++;
                session.savedMs += (long) frames * FRAME_MS;
            }
            frames = quiet = active = low = pitched = noisy = 0;
            sum = sumSq = 0;
        }
    }

    private static boolean periodic(short[] f, double mean) {
        for (int lag = 46; lag <= 176; lag += 2) {
            double ab = 0, aa = 0, bb = 0;
            for (int i = lag; i < FRAME; i += 2) {
                double a = f[i] - mean, b = f[i-lag] - mean;
                aa += a*a; bb += b*b; ab += a*b;
            }
            if (ab > 0 && ab*ab > 0.60 * aa * bb) return true;
        }
        return false;
    }

    private static final class Session {
        final long start;
        long end, sampled, triggers, saved, savedMs, zero;
        String reason;
        Session(long start) { this.start = start; }
    }

    private static synchronized void logSession(File root, Session s) {
        String reason = (s.reason == null ? "unknown" : s.reason).replace('\t', ' ').replace('\n', ' ');
        String line = s.start + "\t" + s.end + "\t" + reason + "\t" + s.sampled + "\t"
                + s.triggers + "\t" + s.saved + "\t" + s.savedMs + "\t" + s.zero + "\n";
        try (FileOutputStream out = new FileOutputStream(new File(root, SESSIONS), true)) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException ignored) {}
    }

    private static void space(File dir, int bytes) throws IOException {
        if (dir.getUsableSpace() < RESERVE + bytes) throw new IOException("存储空间不足，监听已停止");
    }

    private static synchronized void note(File dir, long stamp, String label, int active, int low, int pitched, int noisy, double cv) {
        String line = stamp + "\t" + label + "\t" + active + "\t" + low + "\t" + pitched + "\t" + noisy + "\t"
                + String.format(Locale.US, "%.3f", cv) + "\n";
        try (FileOutputStream out = new FileOutputStream(new File(dir.getParentFile(), NOTES), true)) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException ignored) {}
    }

    private static synchronized long save(File dir, long stamp, String label, byte[] audio, int bytes) throws IOException {
        space(dir, bytes + 44);
        ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(0x46464952).putInt(36 + bytes).putInt(0x45564157).putInt(0x20746d66)
                .putInt(16).putShort((short)1).putShort((short)1).putInt(RATE).putInt(RATE * 2)
                .putShort((short)2).putShort((short)16).putInt(0x61746164).putInt(bytes);
        File dest;
        long name = stamp;
        do { dest = new File(dir, name++ + "_" + label + ".wav"); } while (dest.exists());
        File tmp = File.createTempFile(".clip-", ".part", dir);
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(h.array()); out.write(audio, 0, bytes);
                out.getFD().sync();
            }
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } finally { tmp.delete(); }
        return name - 1;
    }
}
