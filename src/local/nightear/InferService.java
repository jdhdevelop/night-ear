package local.nightear;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 后台模型推理：扫描 clips/ 里尚未推理的片段，用 ModelInfer 算磨牙概率，
 * 追加写 model.tsv（clip_id、概率、判定、模型版本）。充电时自动触发，也可手动启动。
 * 推理只读写本机文件，不碰麦克风，不联网。
 */
public final class InferService extends Service {
    public static volatile boolean running;
    public static volatile String status;
    public static final String ACTION_INFER = "local.nightear.INFER";
    private static final String CHANNEL = "night_infer";
    private static final String TSV = "model.tsv";
    private static final float THRESHOLD = 0.5f;
    private Thread worker;
    private volatile boolean stopping;
    private volatile boolean force; // 手动点击 = 强制重算全部；充电自动 = 增量

    @Override public IBinder onBind(Intent i){return null;}

    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(worker!=null)return START_NOT_STICKY;
        force=intent!=null && intent.getBooleanExtra("force",false);
        status=force?"准备重算":"准备推理";running=true;
        try{
            getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL,"模型推理",NotificationManager.IMPORTANCE_LOW));
            Intent open=new Intent().setClassName(this,"local.nightear.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi=PendingIntent.getActivity(this,3,open,
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            Notification n=new Notification.Builder(this,CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("夜听 · 模型推理中")
                .setContentText("正在分析录音，不耗麦克风")
                .setContentIntent(pi).setOngoing(true).build();
            if(Build.VERSION.SDK_INT>=29)
                startForeground(3001,n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(3001,n);
        }catch(Exception ignored){}
        worker=new Thread(this::run,"night-infer");
        worker.start();
        return START_NOT_STICKY;
    }

    private void run(){
        File root=getFilesDir(), clips=new File(root,"clips");
        ModelInfer model=ModelInfer.load(this);
        if(model==null){status="模型加载失败";finish();return;}
        // 读已推理过的 id：只认同一模型版本；换模型后旧记录作废，自动重算。
        // 手动点「重新推理」时 force=true，忽略全部旧记录。
        String ver=model.version();
        Set<String> done=new HashSet<>();
        List<String> keep=new ArrayList<>(); // 同版本记录，重写 tsv 时保留
        int oldLines=0;
        File tsv=new File(root,TSV);
        if(tsv.exists()){
            try(BufferedReader r=new BufferedReader(new FileReader(tsv))){
                String line;
                while((line=r.readLine())!=null){
                    String[] p=line.split("\t",-1);
                    if(p.length<2)continue;
                    oldLines++;
                    if(!force && p.length>=4 && ver.equals(p[3].trim())){
                        done.add(p[0]);
                        keep.add(line);
                    }
                }
            }catch(IOException ignored){}
        }
        File[] files=clips.listFiles();
        if(files==null){status="没有片段";finish();return;}
        Arrays.sort(files,(a,b)->a.getName().compareTo(b.getName()));
        int total=0,grind=0,n=0;
        StringBuilder out=new StringBuilder();
        for(File f:files){
            if(stopping)break;
            String name=f.getName();
            int us=name.indexOf('_');
            if(us<=0 || !name.toLowerCase().endsWith(".wav"))continue;
            String id=name.substring(0,us);
            if(done.contains(id))continue;
            float p=model.grindProbability(f);
            if(p<0)continue;
            String verdict=p>=THRESHOLD?"grind":"other";
            if("grind".equals(verdict))grind++;
            out.append(id).append('\t').append(String.format(java.util.Locale.US,"%.4f",p))
               .append('\t').append(verdict).append('\t').append(model.version()).append('\n');
            n++;if(n%10==0)status="已推理 "+n+" 段";
        }
        // 覆盖重写：保留同版本旧记录 + 本次新结果；旧版本记录丢弃，避免同一 id 重复
        boolean replaced=oldLines!=keep.size();
        if(out.length()>0 || replaced){
            try(FileOutputStream fo=new FileOutputStream(tsv,false)){
                for(String line:keep)fo.write((line+"\n").getBytes(StandardCharsets.UTF_8));
                fo.write(out.toString().getBytes(StandardCharsets.UTF_8));fo.getFD().sync();
            }catch(IOException e){status="写入失败";finish();return;}
        }
        total=n;
        if(total==0){
            int wavs=0;
            if(files!=null)for(File f:files)if(f.getName().toLowerCase().endsWith(".wav"))wavs++;
            status=wavs==0?"没有片段":"无新片段（"+wavs+" 段已用当前模型推理）";
        }else{
            status=(force||replaced?"完成：重算 ":"完成：")+total+" 段，判磨牙 "+grind+" 段";
        }
        finish();
    }

    private void finish(){
        running=false;
        main.post(()->{
            try{stopForeground(STOP_FOREGROUND_REMOVE);}catch(Exception ignored){}
            stopSelf();
        });
    }
    private final Handler main=new Handler(Looper.getMainLooper());

    @Override public void onDestroy(){stopping=true;worker=null;super.onDestroy();}

    /** 充电广播：插电时自动启动推理。 */
    public static final class PowerReceiver extends BroadcastReceiver{
        @Override public void onReceive(Context ctx,Intent intent){
            if(!Intent.ACTION_POWER_CONNECTED.equals(intent.getAction()))return;
            // 仅在有模型时启动（省电：没模型不打扰）
            if(ModelInfer.load(ctx)==null)return;
            Intent i=new Intent(ctx,InferService.class).setAction(ACTION_INFER);
            if(Build.VERSION.SDK_INT>=26)ctx.startForegroundService(i);
            else ctx.startService(i);
        }
    }

    /** 手动点击：用当前模型重算全部片段。 */
    public static void start(Context ctx){
        start(ctx,true);
    }

    /** force=false 为增量模式（充电广播直接构造 Intent，不带 extra）。 */
    public static void start(Context ctx,boolean force){
        if(running)return;
        Intent i=new Intent(ctx,InferService.class).setAction(ACTION_INFER).putExtra("force",force);
        try{
            if(Build.VERSION.SDK_INT>=26)ctx.startForegroundService(i);
            else ctx.startService(i);
        }catch(Exception ignored){}
    }
}
