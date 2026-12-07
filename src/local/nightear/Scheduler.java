package local.nightear;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.util.Calendar;

/**
 * 到点提醒开始记录。
 * 系统禁止应用在后台启动麦克风前台服务，所以闹钟只负责发通知：
 * 用户点通知后应用进入前台，再由 MainActivity 启动监听。
 */
public final class Scheduler extends BroadcastReceiver {
    static final String ACTION_ALARM = "local.nightear.ALARM";
    private static final String CHANNEL = "night_remind";
    private static final String PREF = "nightear";
    private static final int ALARM_ID = 7, NOTICE_ID = 2;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREF, Context.MODE_PRIVATE); }
    static boolean remindOn(Context c) { return prefs(c).getBoolean("remind_on", false); }
    static int remindHour(Context c) { return prefs(c).getInt("remind_h", 23); }
    static int remindMinute(Context c) { return prefs(c).getInt("remind_m", 0); }
    static boolean stopOn(Context c) { return prefs(c).getBoolean("stop_on", false); }
    static int stopHour(Context c) { return prefs(c).getInt("stop_h", 7); }
    static int stopMinute(Context c) { return prefs(c).getInt("stop_m", 0); }

    /** 重新安排下一次提醒；关闭时撤销闹钟。开机和覆盖安装后也会走这里。 */
    static void reschedule(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        if (am == null) return;
        PendingIntent pi = PendingIntent.getBroadcast(c, ALARM_ID,
                new Intent(c, Scheduler.class).setAction(ACTION_ALARM),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        if (!remindOn(c)) { am.cancel(pi); return; }
        Calendar t = Calendar.getInstance();
        t.set(Calendar.HOUR_OF_DAY, remindHour(c));
        t.set(Calendar.MINUTE, remindMinute(c));
        t.set(Calendar.SECOND, 0);
        t.set(Calendar.MILLISECOND, 0);
        if (t.getTimeInMillis() <= System.currentTimeMillis() + 60000L) t.add(Calendar.DAY_OF_YEAR, 1);
        // 不使用精确闹钟：无需额外权限，睡前几分钟的误差不影响使用。
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t.getTimeInMillis(), pi);
    }

    @Override public void onReceive(Context c, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            reschedule(c);
            return;
        }
        if (!ACTION_ALARM.equals(action)) return;
        reschedule(c);
        if (Monitor.status == null) notify(c);
    }

    private static void notify(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "定时提醒", NotificationManager.IMPORTANCE_DEFAULT));
        Intent open = new Intent().setClassName(c, "local.nightear.MainActivity")
                .setAction(MainActivity.ACTION_AUTO_START)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, 8, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("该开始记录了")
                .setContentText("点一下开始监听夜间声音")
                .setAutoCancel(true)
                .setContentIntent(pi)
                .addAction(new Notification.Action.Builder(null, "开始记录", pi).build())
                .build();
        try { nm.notify(NOTICE_ID, n); } catch (SecurityException ignored) { }
    }
}
