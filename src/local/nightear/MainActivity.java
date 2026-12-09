package local.nightear;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import java.util.zip.*;

public final class MainActivity extends Activity {
    private static final int BG=0xff0c1220, PANEL=0xff182338, PANEL2=0xff222f48, INK=0xfff4f7ff,
        MUTED=0xff97a6c0, MINT=0xff78e3c2, ACCENT=0xff9db0ff, WARN=0xffffb570, SOFT=0xfff0a58c;
    private static final int[] KIND_COLOR={0xff78e3c2,0xffffb570,0xff9db0ff,0xffb0bdd4};
    private static final String[] LABEL={"snore","grind","voice","other"}, NAME={"鼾声","磨牙","人声","其他"};
    private static final Pattern FILE=Pattern.compile("(\\d+)_(snore|grind|voice|other)\\.wav");
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("HH:mm:ss", Locale.CHINA);
    private static final int PERMS=51, EXPORT_WAV=52, EXPORT_DATASET=53, IMPORT_MODEL=54;
    private static final String KEY_CONSENT="consent_once";
    static final String ACTION_AUTO_START="local.nightear.AUTO_START";
    private static final ExecutorService fileWorker=Executors.newSingleThreadExecutor();
    // 文件任务跨旋转继续；状态和版本仅在主线程更新。
    private static boolean fileWorking;
    private static long fileRevision;
    private long seenRevision;
    private String exportName;
    private boolean datasetExport;
    /** 待导出的片段集合；null 表示沿用旧的「全部」行为。 */
    private List<Clip> exportClips;
    private Button batch;
    private AlertDialog selectionDialog, deleteDialog;
    private boolean wasLocked;
    private static long startingUntil;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final NavigableMap<LocalDate,List<Clip>> nights=new TreeMap<>(Collections.reverseOrder());
    private LocalDate night;
    private List<Clip> clips=Collections.emptyList();
    private final ClipAdapter adapter=new ClipAdapter();
    private TextView state, details, summary, statusPill, warnText, evidenceNote, inventory, digestNote, scheduleLine, inferState;
    private LinearLayout evidenceBox, digestBox, statsBox;
    private View pageAnalyze, pageData;
    private Button tabAnalyze, tabData;
    private Map<Long,String> notes=Collections.emptyMap();
    private Map<Long,Integer> marks=new HashMap<>();
    private Map<Long,Boolean> stars=new HashMap<>();
    private List<Clip> shown=Collections.emptyList();
    private int filterMark=-2;
    private final boolean[] filterTimes={true,true,true,true,true,true,true,true};
    private Button markFilterBtn;
    private TextView filterState;
    private final List<SessionRec> sessionRecords=new ArrayList<>();
    private Button toggle, picker;
    private SharedPreferences prefs;
    private MediaPlayer player;
    private Clip playing;
    private boolean visible, busyBefore, stopping, permissionPending;
    private String message="";
    private int generation;
    private long lastScan;

    @Override public void onCreate(Bundle saved){
        setTheme(android.R.style.Theme_Material_NoActionBar); super.onCreate(saved);
        prefs=getSharedPreferences("nightear",MODE_PRIVATE);
        getWindow().setStatusBarColor(BG); getWindow().setNavigationBarColor(BG);
        LinearLayout root=column(); root.setBackgroundColor(BG); root.setFitsSystemWindows(true);
        LinearLayout sticky=column(); sticky.setBackgroundColor(BG); sticky.setPadding(dp(16),dp(20),dp(16),dp(12));
        ListView list=new ListView(this); list.setBackgroundColor(BG);
        list.setDivider(new android.graphics.drawable.ColorDrawable(0)); list.setDividerHeight(dp(8));
        list.setPadding(dp(16),0,dp(16),dp(24)); list.setClipToPadding(false);
        LinearLayout head=column(); head.setPadding(0,dp(8),0,dp(6));
        // 两页内容：分析页（可滚动）与数据页（原 ListView）
        android.widget.ScrollView analyzeScroll=new android.widget.ScrollView(this);
        analyzeScroll.setBackgroundColor(BG); analyzeScroll.setFillViewport(true);
        LinearLayout analyze=column(); analyze.setPadding(dp(16),dp(12),dp(16),dp(24));
        analyzeScroll.addView(analyze);
        pageAnalyze=analyzeScroll;

        LinearLayout brand=new LinearLayout(this); brand.setOrientation(LinearLayout.HORIZONTAL); brand.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout brandText=column(); brandText.addView(text("NIGHT EAR  ·  睡眠声音手记",12,MINT)); brandText.addView(text("夜听",32,INK));
        brand.addView(brandText,new LinearLayout.LayoutParams(0,-2,1));
        statusPill=text("未在监测",12,MINT); statusPill.setBackground(pill(PANEL2,20));
        statusPill.setPadding(dp(12),dp(6),dp(12),dp(6)); statusPill.setTextColor(MINT); brand.addView(statusPill);
        sticky.addView(brand);

        LinearLayout card=column(); card.setPadding(dp(18),dp(18),dp(18),dp(16)); card.setBackground(pill(PANEL,18));
        state=text("",22,INK); card.addView(state);
        details=text("",14,MUTED); card.addView(details);
        warnText=text("",13,WARN); warnText.setVisibility(View.GONE); card.addView(warnText);
        TextView privacy=text("本机自用 · 录音仅存本机，可随时删除或导出",12,MUTED);
        LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,-2); cp.topMargin=dp(6); card.addView(privacy,cp);
        toggle=button("开始监测"); toggle.setAllCaps(false); toggle.setTextSize(16); toggle.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        toggle.setMinHeight(dp(52)); toggle.setBackground(pill(MINT,14)); toggle.setTextColor(BG);
        LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(-1,-2); tp.topMargin=dp(10); card.addView(toggle,tp);
        scheduleLine=text("",12,ACCENT); scheduleLine.setPadding(0,dp(8),0,0);
        scheduleLine.setOnClickListener(v->editSchedule()); card.addView(scheduleLine);
        LinearLayout.LayoutParams cardLp=new LinearLayout.LayoutParams(-1,-2); cardLp.topMargin=dp(16); sticky.addView(card,cardLp);

        LinearLayout digest=column(); digest.setPadding(dp(18),dp(16),dp(18),dp(16)); digest.setBackground(pill(PANEL,18));
        digest.addView(text("最近一夜",18,INK)); digest.addView(text("以磨牙为重点的当晚摘要",12,MUTED));
        digestBox=column(); digestBox.setPadding(0,dp(10),0,dp(4)); digest.addView(digestBox);
        digestNote=text("",12,MUTED); digest.addView(digestNote);
        LinearLayout.LayoutParams dgLp=new LinearLayout.LayoutParams(-1,-2); dgLp.topMargin=dp(4); analyze.addView(digest,dgLp);

        LinearLayout ev=column(); ev.setPadding(dp(18),dp(16),dp(18),dp(16)); ev.setBackground(pill(PANEL2,18));
        ev.addView(text("采样账本",18,INK)); ev.addView(text("只保存触发片段，不写整夜录音",12,MUTED));
        evidenceBox=column(); evidenceBox.setPadding(0,dp(10),0,dp(4)); ev.addView(evidenceBox);
        evidenceNote=text("",12,MUTED); ev.addView(evidenceNote);
        LinearLayout.LayoutParams evLp=new LinearLayout.LayoutParams(-1,-2); evLp.topMargin=dp(10); analyze.addView(ev,evLp);

        // 声音分布（原弹窗内容，改为直接铺在分析页）
        LinearLayout dist=column(); dist.setPadding(dp(18),dp(16),dp(18),dp(16)); dist.setBackground(pill(PANEL,18));
        dist.addView(text("声音分布",18,INK)); dist.addView(text("按当前所选夜晚统计，条形表示时长占比",12,MUTED));
        statsBox=column(); statsBox.setPadding(0,dp(10),0,dp(4)); dist.addView(statsBox);
        analyze.addView(dist,evLp);

        LinearLayout.LayoutParams slp=new LinearLayout.LayoutParams(-1,-2); slp.topMargin=dp(20);
        head.addView(text("夜间记录",22,INK),slp); head.addView(text("当日 12:00 至次日 12:00 归为同一夜",12,MUTED));
        picker=button("选择夜晚"); styleSecondary(picker);
        LinearLayout.LayoutParams plp=new LinearLayout.LayoutParams(-1,-2); plp.topMargin=dp(10); head.addView(picker,plp);
        LinearLayout filters=new LinearLayout(this); filters.setOrientation(LinearLayout.HORIZONTAL);
        markFilterBtn=button("只看我标记的"); styleSecondary(markFilterBtn);
        Button timeFilter=button("时间筛选"); styleSecondary(timeFilter);
        filters.addView(markFilterBtn,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams tfp=new LinearLayout.LayoutParams(0,-2,1); tfp.leftMargin=dp(8); filters.addView(timeFilter,tfp);
        LinearLayout.LayoutParams flp=new LinearLayout.LayoutParams(-1,-2); flp.topMargin=dp(8); head.addView(filters,flp);
        filterState=text("",12,MUTED); head.addView(filterState);
        markFilterBtn.setOnClickListener(v->{filterMark=filterMark==-3?-2:-3;saveFilter();displayNight();});
        timeFilter.setOnClickListener(v->editFilter());
        LinearLayout actions=new LinearLayout(this); actions.setOrientation(LinearLayout.HORIZONTAL);
        batch=button("批量删除"); styleSecondary(batch); batch.setEnabled(false); batch.setOnClickListener(v->selectForDelete());
        Button wipe=button("清空全部"); styleSecondary(wipe); wipe.setOnClickListener(v->confirmDeleteAll());
        actions.addView(batch,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams wlp=new LinearLayout.LayoutParams(0,-2,1); wlp.leftMargin=dp(8); actions.addView(wipe,wlp);
        LinearLayout.LayoutParams alp=new LinearLayout.LayoutParams(-1,-2); alp.topMargin=dp(8); head.addView(actions,alp);
        LinearLayout inferRow=new LinearLayout(this); inferRow.setOrientation(LinearLayout.HORIZONTAL);
        Button inferBtn=button("重新推理"); styleSecondary(inferBtn);
        inferBtn.setOnClickListener(v->{if(!filesLocked()){InferService.start(this);toast("已开始在后台重算全部片段");}});
        Button importModelBtn=button("导入模型"); styleSecondary(importModelBtn);
        importModelBtn.setOnClickListener(v->importModel());
        inferRow.addView(inferBtn,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams imp=new LinearLayout.LayoutParams(0,-2,1); imp.leftMargin=dp(8); inferRow.addView(importModelBtn,imp);
        LinearLayout.LayoutParams irp=new LinearLayout.LayoutParams(-1,-2); irp.topMargin=dp(8); head.addView(inferRow,irp);
        inferState=text("",12,MUTED);
        LinearLayout.LayoutParams isp=new LinearLayout.LayoutParams(-1,-2); isp.topMargin=dp(6); head.addView(inferState,isp);
        Button dataset=button("导出训练数据集（可筛选）"); styleSecondary(dataset);
        LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(-1,-2); dlp.topMargin=dp(8); head.addView(dataset,dlp);
        dataset.setOnClickListener(v->prepareDatasetExport());
        inventory=text("正在统计…",12,MINT); head.addView(inventory);
        summary=text("正在读取片段…",13,MUTED); head.addView(summary);
        if(saved!=null)exportName=saved.getString("exportName");
        View edge=new View(this); edge.setBackgroundColor(0xff2c3a55);
        // 两页内容区
        FrameLayout pages=new FrameLayout(this);
        analyzeScroll.setVisibility(View.VISIBLE);
        list.setVisibility(View.GONE);
        pages.addView(analyzeScroll,new FrameLayout.LayoutParams(-1,-1));
        pages.addView(list,new FrameLayout.LayoutParams(-1,-1));
        pageData=list;
        // 底部菜单
        LinearLayout nav=new LinearLayout(this); nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(PANEL); nav.setPadding(0,dp(6),0,dp(6));
        tabAnalyze=navTab("分析"); tabData=navTab("数据");
        tabAnalyze.setOnClickListener(v->switchPage(true));
        tabData.setOnClickListener(v->switchPage(false));
        nav.addView(tabAnalyze,new LinearLayout.LayoutParams(0,-2,1));
        nav.addView(tabData,new LinearLayout.LayoutParams(0,-2,1));
        root.addView(sticky,new LinearLayout.LayoutParams(-1,-2));
        root.addView(edge,new LinearLayout.LayoutParams(-1,dp(1)));
        root.addView(pages,new LinearLayout.LayoutParams(-1,0,1));
        root.addView(nav,new LinearLayout.LayoutParams(-1,-2));
        list.addHeaderView(head,null,false); list.setAdapter(adapter); setContentView(root);
        updateTabs();
        if(saved!=null){ permissionPending=saved.getBoolean("perm"); String n=saved.getString("night"); if(n!=null) night=LocalDate.parse(n); }
        Scheduler.reschedule(this);
        filterMark=prefs.getInt("filter_mark",-2);
        String bits=prefs.getString("filter_bits",null);
        if(bits!=null && bits.length()==8)for(int i=0;i<8;i++)filterTimes[i]=bits.charAt(i)=='1';
        toggle.setOnClickListener(v->{ if(Monitor.status!=null || starting()) stopMonitor(); else requestStart(); });
        picker.setOnClickListener(v->{ LocalDate[] days=nights.keySet().toArray(new LocalDate[0]); String[] names=new String[days.length]; for(int i=0;i<days.length;i++) names[i]=days[i]+" 夜";
            new AlertDialog.Builder(this).setTitle("选择夜晚").setSingleChoiceItems(names,Arrays.asList(days).indexOf(night),(d,i)->{release(); night=days[i]; displayNight(); d.dismiss();}).setNegativeButton("取消",null).show(); });
    }
    @Override protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b); b.putString("exportName",exportName); b.putBoolean("perm",permissionPending); if(night!=null)b.putString("night",night.toString());}
    @Override protected void onResume(){super.onResume();visible=true; scan(); tick.run();
        Intent incoming=getIntent();
        if(incoming!=null && ACTION_AUTO_START.equals(incoming.getAction())){
            incoming.setAction(null);
            main.postDelayed(()->{ if(visible && !busy()) requestStart(); },500);
        }}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent); setIntent(intent);}
    @Override protected void onPause(){visible=false; main.removeCallbacks(tick); release(); super.onPause();}
    @Override protected void onDestroy(){generation++; io.shutdownNow(); super.onDestroy();}
    private boolean starting(){return startingUntil>SystemClock.elapsedRealtime();}
    private boolean busy(){return Monitor.status!=null || starting() || stopping;}
    private final Runnable tick=new Runnable(){public void run(){if(!visible)return; render(); if(busy() && SystemClock.elapsedRealtime()-lastScan>15000)scan(); main.postDelayed(this,500);}};
    private Button navTab(String label){
        Button b=new Button(this); b.setText(label); b.setAllCaps(false);
        b.setTextSize(14); b.setBackgroundColor(0); b.setPadding(0,dp(8),0,dp(8));
        return b;
    }
    private void switchPage(boolean analyze){
        analyzeNow=analyze;
        pageAnalyze.setVisibility(analyze?View.VISIBLE:View.GONE);
        pageData.setVisibility(analyze?View.GONE:View.VISIBLE);
        updateTabs();
    }
    private void updateTabs(){
        tabAnalyze.setTextColor(analyzeNow?MINT:MUTED);
        tabData.setTextColor(analyzeNow?MUTED:MINT);
    }
    private boolean analyzeNow=true;
    private void render(){
        String s=Monitor.status; if(s!=null)startingUntil=0; else if(stopping)stopping=false;
        if(startingUntil!=0 && !starting()){startingUntil=0;message="服务未启动，请检查麦克风权限后重试。";}
        boolean active=busy(); if(active && player!=null)release();
        if(active!=busyBefore){busyBefore=active; adapter.notifyDataSetChanged(); if(!active)scan();}
        boolean locked=filesLocked();
        if(locked!=wasLocked){wasLocked=locked;adapter.notifyDataSetChanged();}
        if(locked){if(selectionDialog!=null)selectionDialog.dismiss();if(deleteDialog!=null)deleteDialog.dismiss();}
        if(seenRevision!=fileRevision){seenRevision=fileRevision;scan();}
        batch.setEnabled(!locked && !shown.isEmpty());
        String error=Monitor.error;
        String shown=stopping?"正在停止":s!=null?"监测中":starting()?"正在启动":"未在监测";
        state.setText(shown); statusPill.setText(shown); statusPill.setTextColor(active?MINT:MUTED);
        details.setText(s!=null?(s.isEmpty()?"麦克风使用中 · 回放已暂停":s+" · 回放已暂停"):starting()?"正在准备麦克风…":!message.isEmpty()?message:error!=null && !error.isEmpty()?error:"开启后记录夜间声音，停止后可回听。");
        String w=Monitor.warning; warnText.setText(w==null?"":w); warnText.setVisibility(w==null?View.GONE:View.VISIBLE);
        toggle.setEnabled(!stopping && !permissionPending && !fileWorking && exportName==null);
        toggle.setText(active?"停止监测":"开始监测"); toggle.setBackground(pill(active?SOFT:MINT,14));
        scheduleLine.setText(scheduleSummary());
        if(inferState!=null){
            String is=InferService.running?"推理中…":(InferService.status==null?"":InferService.status);
            inferState.setText(is);
            inferState.setTextColor(InferService.running?WARN:MUTED);
        }
        // 推理写完 model.tsv 后自动刷新列表（检测文件修改时间）
        File mf=new File(getFilesDir(),"model.tsv");
        long mm=mf.exists()?mf.lastModified():0;
        if(mm!=modelMtime){modelMtime=mm;if(mm>0)scan();}
    }
    private long modelMtime;
    private boolean granted(String p){return checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED;}
    private void requestStart(){
        if(!prefs.getBoolean(KEY_CONSENT,false)){ confirmOnce(); return; }
        startWithPermissions();
    }
    // 自用模式：首次开启时确认一次，写入本机偏好后不再出现。
    private void confirmOnce(){
        new AlertDialog.Builder(this).setTitle("首次使用确认")
            .setMessage("开启监测期间会使用麦克风监听夜间声音，只在触发声音时保存短片段。录音仅存本机、不上传，可随时删除或导出。\n\n本确认只出现一次，之后点开始监测即可直接开启。")
            .setPositiveButton("同意并开始",(d,w)->{
                prefs.edit().putBoolean(KEY_CONSENT,true).apply();
                startWithPermissions();
            })
            .setNegativeButton("取消",null).show();
    }
    private void startWithPermissions(){
        ArrayList<String> missing=new ArrayList<>(); if(!granted(Manifest.permission.RECORD_AUDIO))missing.add(Manifest.permission.RECORD_AUDIO);
        if(Build.VERSION.SDK_INT>=33 && !granted(Manifest.permission.POST_NOTIFICATIONS))missing.add(Manifest.permission.POST_NOTIFICATIONS);
        if(missing.isEmpty()){startMonitor();return;} permissionPending=true;render();requestPermissions(missing.toArray(new String[0]),PERMS);
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] results){super.onRequestPermissionsResult(r,p,results);if(r!=PERMS)return; permissionPending=false;
        if(results.length==0){render();return;}
        if(!granted(Manifest.permission.RECORD_AUDIO) || (Build.VERSION.SDK_INT>=33 && !granted(Manifest.permission.POST_NOTIFICATIONS))){
            message="未开始监测。请允许使用麦克风，并允许通知以显示监测状态。";render();new AlertDialog.Builder(this).setMessage(message).setNegativeButton("暂不",null).setPositiveButton("应用设置",(d,w)->startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())))).show();return;}
        startMonitor();
    }
    private void startMonitor(){if(!prefs.getBoolean(KEY_CONSENT,false) || busy())return; release();message="";
        Intent launch=new Intent(this,Monitor.class); long stopAt=stopAt(); if(stopAt>0)launch.putExtra(Monitor.EXTRA_STOP_AT,stopAt);
        try{startForegroundService(launch);startingUntil=SystemClock.elapsedRealtime()+8000;}catch(RuntimeException e){message="无法启动监测："+e.getLocalizedMessage();}render();}
    /** 自动停止的绝对时间；未开启时返回 0，由服务按 10 小时上限结束。 */
    private long stopAt(){
        if(!Scheduler.stopOn(this))return 0;
        Calendar t=Calendar.getInstance();
        t.set(Calendar.HOUR_OF_DAY,Scheduler.stopHour(this)); t.set(Calendar.MINUTE,Scheduler.stopMinute(this));
        t.set(Calendar.SECOND,0); t.set(Calendar.MILLISECOND,0);
        if(t.getTimeInMillis()<=System.currentTimeMillis()+60000L)t.add(Calendar.DAY_OF_YEAR,1);
        return t.getTimeInMillis();
    }
    private static String hhmm(int h,int m){return String.format(Locale.CHINA,"%02d:%02d",h,m);}
    private String scheduleSummary(){
        boolean r=Scheduler.remindOn(this), s=Scheduler.stopOn(this);
        if(!r && !s)return "定时：未开启 · 点此设置";
        StringBuilder b=new StringBuilder("定时：");
        if(r)b.append("每晚 ").append(hhmm(Scheduler.remindHour(this),Scheduler.remindMinute(this))).append(" 提醒开始");
        if(r && Build.VERSION.SDK_INT>=33 && !granted(Manifest.permission.POST_NOTIFICATIONS))b.append("（缺通知权限，提醒不会弹出）");
        if(r && s)b.append(" · ");
        if(s)b.append(hhmm(Scheduler.stopHour(this),Scheduler.stopMinute(this))).append(" 自动停止");
        return b.toString();
    }
    private void editSchedule(){
        LinearLayout box=column(); box.setPadding(dp(20),dp(14),dp(20),dp(4));
        final CheckBox remind=new CheckBox(this); remind.setTextColor(INK); remind.setTextSize(14);
        remind.setText("到点提醒我开始记录"); remind.setChecked(Scheduler.remindOn(this)); box.addView(remind);
        final int[] rh={Scheduler.remindHour(this),Scheduler.remindMinute(this)};
        final Button pickRemind=button("提醒时间  "+hhmm(rh[0],rh[1])); styleSecondary(pickRemind);
        pickRemind.setOnClickListener(v->new TimePickerDialog(this,(view,h,m)->{rh[0]=h;rh[1]=m;pickRemind.setText("提醒时间  "+hhmm(h,m));},rh[0],rh[1],true).show());
        LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,-2); rlp.topMargin=dp(4); box.addView(pickRemind,rlp);
        final CheckBox stop=new CheckBox(this); stop.setTextColor(INK); stop.setTextSize(14);
        stop.setText("到点自动停止监听"); stop.setChecked(Scheduler.stopOn(this));
        LinearLayout.LayoutParams slp2=new LinearLayout.LayoutParams(-1,-2); slp2.topMargin=dp(12); box.addView(stop,slp2);
        final int[] sh={Scheduler.stopHour(this),Scheduler.stopMinute(this)};
        final Button pickStop=button("停止时间  "+hhmm(sh[0],sh[1])); styleSecondary(pickStop);
        pickStop.setOnClickListener(v->new TimePickerDialog(this,(view,h,m)->{sh[0]=h;sh[1]=m;pickStop.setText("停止时间  "+hhmm(h,m));},sh[0],sh[1],true).show());
        box.addView(pickStop,rlp);
        LinearLayout.LayoutParams nlp=new LinearLayout.LayoutParams(-1,-2); nlp.topMargin=dp(10);
        box.addView(text("系统不允许应用在后台自动开麦，所以提醒时间只发通知，点一下即开始。自动停止由正在运行的服务自己完成，不需要任何操作。",12,MUTED),nlp);
        new AlertDialog.Builder(this).setTitle("定时").setView(box)
            .setPositiveButton("保存",(d,w)->{
                prefs.edit().putBoolean("remind_on",remind.isChecked()).putInt("remind_h",rh[0]).putInt("remind_m",rh[1])
                    .putBoolean("stop_on",stop.isChecked()).putInt("stop_h",sh[0]).putInt("stop_m",sh[1]).apply();
                Scheduler.reschedule(this); render(); toast("定时已保存");
            })
            .setNegativeButton("取消",null).show();
    }
    private void stopMonitor(){try{stopService(new Intent(this,Monitor.class));startingUntil=0;stopping=Monitor.status!=null;message="";}catch(SecurityException e){toast("无法停止服务，请检查应用设置");}render();}

    private static final class Clip {
        final File file; final long millis; final ZonedDateTime time;
        int kind, autoKind; boolean manual, starred;
        float modelP=-1; // 模型磨牙概率，-1=未推理
        Clip(File f,int k,long ms,long stamp,ZoneId zone){file=f;kind=k;autoKind=k;millis=ms;time=Instant.ofEpochMilli(stamp).atZone(zone);}
    }
    /** 读 model.tsv: clip_id \t p_grind \t verdict \t version */
    private Map<Long,Float> readModel(){
        Map<Long,Float> out=new HashMap<>();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(new File(getFilesDir(),"model.tsv")),StandardCharsets.UTF_8))){
            String line;
            while((line=r.readLine())!=null){
                String[] p=line.split("\t");
                if(p.length>=2)try{out.put(Long.parseLong(p[0]),Float.parseFloat(p[1]));}catch(NumberFormatException ignored){}
            }
        }catch(IOException ignored){}
        return out;
    }
    private static long u32(RandomAccessFile in)throws IOException{return Integer.toUnsignedLong(Integer.reverseBytes(in.readInt()));}
    private static long wavMillis(File f)throws IOException{
        try(RandomAccessFile in=new RandomAccessFile(f,"r")){
            long end=in.length(); if(end<12 || in.readInt()!=0x52494646)return -1; in.skipBytes(4); if(in.readInt()!=0x57415645)return -1;
            long rate=0,data=0; while(in.getFilePointer()+8<=end){int id=in.readInt();long size=u32(in),pos=in.getFilePointer(); if(size>end-pos)return -1;
                if(id==0x666d7420 && size>=16){int format=Short.reverseBytes(in.readShort()),channels=Short.reverseBytes(in.readShort()); long hz=u32(in); rate=u32(in);if(format!=1 || channels!=1 || hz!=16000 || rate==0)return -1;}
                if(id==0x64617461)data=size; if(data>0 && rate>0)return data*1000/rate; in.seek(pos+size+(size&1));
            }return -1;
        }
    }
    private void scan(){final int version=++generation;lastScan=SystemClock.elapsedRealtime(); File dir=new File(getFilesDir(),"clips");
        io.execute(()->{NavigableMap<LocalDate,List<Clip>> found=new TreeMap<>(Collections.reverseOrder()); ZoneId zone=ZoneId.systemDefault(); File[] files=dir.listFiles();
            Map<Long,Integer> foundMarks=readMarks(); Map<Long,Boolean> foundStars=readStars();
            Map<Long,Float> foundModel=readModel();
            if(files!=null)for(File f:files){if(Thread.currentThread().isInterrupted())return;Matcher m=FILE.matcher(f.getName());if(!m.matches())continue;
                try{long stamp=Long.parseLong(m.group(1)),ms=wavMillis(f); if(ms<0)continue;Clip c=new Clip(f,Arrays.asList(LABEL).indexOf(m.group(2)),ms,stamp,zone);
                    Integer mk=foundMarks.get(stamp); if(mk!=null && mk>=0 && mk<4){c.kind=mk;c.manual=true;}
                    Boolean st=foundStars.get(stamp); if(st!=null)c.starred=st;
                    Float mp=foundModel.get(stamp); if(mp!=null)c.modelP=mp;
                    // 模型判定仅在无人工标记时生效：>=0.8 自动采纳磨牙，0.5~0.8 保留规则标签但标「疑似」
                    if(!c.manual && mp!=null && mp>=0.8f)c.kind=1;
                    LocalDate date=c.time.toLocalDate(); if(c.time.getHour()<12)date=date.minusDays(1);found.computeIfAbsent(date,key->new ArrayList<>()).add(c);
                }catch(IOException | NumberFormatException ignored){} }
            for(List<Clip> group:found.values())group.sort((a,b)->b.time.compareTo(a.time));
            List<SessionRec> sessions=readSessions(zone);
            Map<Long,String> foundNotes=readNotes();
            main.post(()->{if(version!=generation || isDestroyed())return;nights.clear();nights.putAll(found);
                sessionRecords.clear();sessionRecords.addAll(sessions);notes=foundNotes;marks=foundMarks;stars=foundStars;displayNight();});});}
    private Map<Long,Integer> readMarks(){
        Map<Long,Integer> out=new HashMap<>();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(new File(getFilesDir(),"marks.tsv")),StandardCharsets.UTF_8))){
            String line; while((line=r.readLine())!=null){String[] p=line.split("\t",-1);
                if(p.length>=2)try{out.put(Long.parseLong(p[0]),Integer.parseInt(p[1]));}catch(NumberFormatException ignored){}
            }
        }catch(IOException ignored){}
        return out;
    }
    private Map<Long,Boolean> readStars(){
        Map<Long,Boolean> out=new HashMap<>();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(new File(getFilesDir(),"stars.tsv")),StandardCharsets.UTF_8))){
            String line; while((line=r.readLine())!=null){String[] p=line.split("\t",-1);
                if(p.length>=2)try{out.put(Long.parseLong(p[0]),Boolean.parseBoolean(p[1]));}catch(NumberFormatException ignored){}
            }
        }catch(IOException ignored){}
        return out;
    }
    private void appendFlag(String name,String line){
        try(FileOutputStream out=new FileOutputStream(new File(getFilesDir(),name),true)){
            out.write((line+"\n").getBytes(StandardCharsets.UTF_8));out.getFD().sync();
        }catch(IOException e){toast("保存失败，请检查存储空间");}
    }
    private void saveFilter(){
        StringBuilder bits=new StringBuilder(8); for(boolean b:filterTimes)bits.append(b?'1':'0');
        prefs.edit().putInt("filter_mark",filterMark).putString("filter_bits",bits.toString()).apply();
    }
    private Map<Long,String> readNotes(){
        Map<Long,String> out=new HashMap<>(); File f=new File(getFilesDir(),"notes.tsv");
        try(BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(f),StandardCharsets.UTF_8))){
            String line; while((line=r.readLine())!=null){String[] p=line.split("\t",-1);
                if(p.length<7)continue;
                try{
                    int active=Integer.parseInt(p[2]),low=Integer.parseInt(p[3]),pitched=Integer.parseInt(p[4]),noisy=Integer.parseInt(p[5]);
                    int kind=Arrays.asList(LABEL).indexOf(p[1]);
                    out.put(Long.parseLong(p[0]),"自动判定为疑似"+(kind<0?"其他":NAME[kind])+" · 响声 "+String.format(Locale.CHINA,"%.1f",active*0.02)
                        +" 秒 · 低频帧 "+share(low,active)+" · 浊音帧 "+share(pitched,active)+" · 高频宽带帧 "+share(noisy,active)
                        +" · 音量波动 "+String.format(Locale.CHINA,"%.2f",Double.parseDouble(p[6])));
                }catch(NumberFormatException ignored){}
            }
        }catch(IOException ignored){}
        return out;
    }
    private static String share(int a,int b){return b<=0?"0%":Math.round(100.0*a/b)+"%";}
    private static long stampOf(Clip c){String n=c.file.getName(); return Long.parseLong(n.substring(0,n.indexOf('_')));}
    private static final class SessionRec {
        final LocalDate night; final long monitorMs, sampledMs, savedMs, zero;
        final int triggers, saved; final String reason;
        SessionRec(String[] p,ZoneId zone){
            long st=Long.parseLong(p[0]),en=Long.parseLong(p[1]);
            reason=p[2]; long frames=Long.parseLong(p[3]);
            triggers=(int)Long.parseLong(p[4]); saved=(int)Long.parseLong(p[5]);
            savedMs=Long.parseLong(p[6]); zero=Long.parseLong(p[7]);
            monitorMs=Math.max(0,en-st); sampledMs=frames*20L;
            ZonedDateTime t=Instant.ofEpochMilli(st).atZone(zone);
            LocalDate d=t.toLocalDate(); if(t.getHour()<12)d=d.minusDays(1); night=d;
        }
    }
    private List<SessionRec> readSessions(ZoneId zone){
        List<SessionRec> out=new ArrayList<>(); File f=new File(getFilesDir(),"sessions.tsv");
        try(BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(f),StandardCharsets.UTF_8))){
            String line; while((line=r.readLine())!=null){String[] p=line.split("\t",-1);
                if(p.length<8)continue; try{out.add(new SessionRec(p,zone));}catch(NumberFormatException ignored){} }
        }catch(IOException ignored){}
        return out;
    }
    private static String compact(long ms){long s=ms/1000,m=s/60,h=m/60;
        return h>0?h+"小时"+(m%60)+"分":m>0?m+"分"+(s%60)+"秒":s+"秒";}
    private void renderEvidence(){
        evidenceBox.removeAllViews();
        long monitor=0,sampled=0,savedMs=0,zero=0,frames=0; int triggers=0,saved=0,errors=0;
        String firstError=null;
        for(SessionRec s:sessionRecords)if(night!=null && night.equals(s.night)){
            monitor+=s.monitorMs;sampled+=s.sampledMs;savedMs+=s.savedMs;zero+=s.zero;
            frames+=s.sampledMs/20;triggers+=s.triggers;saved+=s.saved;
            if(s.reason.startsWith("error:")){errors++;if(firstError==null)firstError=s.reason.substring(6);}
        }
        if(monitor==0){
            evidenceBox.addView(text("本夜暂无监听会话记录",15,MUTED));
            evidenceNote.setText("完成一次监测后，这里会显示监听时长与落盘比例。服务若被系统终止，可能不会留下记录。");
            evidenceNote.setTextColor(MUTED);
            return;
        }
        double kept=(double)savedMs/monitor, skipped=Math.max(0,100*(1-kept));
        evidenceBox.addView(metricRow("监听时长",compact(monitor),"实际采样",compact(sampled)));
        evidenceBox.addView(metricRow("落盘片段",compact(savedMs),"未落盘比例",String.format(Locale.CHINA,"%.1f%%",skipped)));
        StringBuilder note=new StringBuilder("触发 ").append(triggers).append(" 次 · 保存 ").append(saved)
            .append(" 段 · 片段总时长 ").append(compact(savedMs))
            .append("\n监听 ").append(compact(monitor)).append("，仅写入 ").append(compact(savedMs))
            .append("，其余时间未产生文件。账本按监听开始时间归夜。");
        if(errors>0)note.append("\n").append(errors).append(" 次会话异常结束");
        if(firstError!=null)note.append("：").append(firstError);
        if(frames>0 && zero>frames*0.5)note.append("\n检测到大量全零音频帧，麦克风可能被系统静音。");
        evidenceNote.setText(note.toString());
        evidenceNote.setTextColor((errors>0 || (frames>0 && zero>frames*0.5))?WARN:MUTED);
    }
    private LinearLayout metricRow(String k1,String v1,String k2,String v2){
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);row.setPadding(0,dp(6),0,dp(2));
        row.addView(metric(k1,v1),new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.leftMargin=dp(10);
        row.addView(metric(k2,v2),lp);return row;
    }
    private LinearLayout metric(String key,String value){
        LinearLayout cell=column();cell.setBackground(pill(PANEL,12));cell.setPadding(dp(12),dp(10),dp(12),dp(10));
        TextView v=text(value,19,INK);v.setTypeface(Typeface.DEFAULT,Typeface.BOLD);cell.addView(v);
        cell.addView(text(key,12,MUTED));return cell;
    }
    private static String duration(long ms){long s=Math.round(ms/1000.0); return ms>0 && s==0?"不足1秒":s>=60?s/60+"分"+s%60+"秒":s+"秒";}
    private void displayNight(){if(night==null || !nights.containsKey(night))night=nights.isEmpty()?null:nights.firstKey();
        clips=night==null?Collections.emptyList():nights.get(night); picker.setEnabled(night!=null);picker.setText(night==null?"暂无夜间记录":night+" 夜　·　切换");
        applyFilter();
        StringBuilder fs=new StringBuilder("筛选：");
        if(filterMark==-2)fs.append("全部");
        else if(filterMark==-3)fs.append("只看我标记的");
        else if(filterMark==-1)fs.append("只看未标记");
        else fs.append("我标记的").append(NAME[filterMark]);
        int on=0;for(boolean b:filterTimes)if(b)on++;
        if(on<8)fs.append(" · ").append(on).append(" 个时段");
        fs.append(" · 显示 ").append(shown.size()).append("/").append(clips.size()).append(" 段");
        filterState.setText(fs.toString());
        markFilterBtn.setText(filterMark==-3?"显示全部":"只看我标记的");
        markFilterBtn.setBackground(pill(filterMark==-3?SOFT:PANEL2,12));
        markFilterBtn.setTextColor(filterMark==-3?BG:INK);
        long total=0;int[] count=new int[4]; long[] lengths=new long[4];for(Clip c:clips){total+=c.millis;count[c.kind]++;lengths[c.kind]+=c.millis;}
        StringBuilder b=new StringBuilder(clips.size()+" 个片段　·　共 "+duration(total));for(int i=0;i<4;i++)b.append(i%2==0?"\n":"　").append(NAME[i]).append(" ").append(count[i]).append("段/").append(duration(lengths[i]));
        int all=0;for(List<Clip> l:nights.values())all+=l.size();
        inventory.setText(nights.isEmpty()?"全部录音：0 个片段":"全部录音："+all+" 个片段 · "+nights.size()+" 个夜晚");
        summary.setText(clips.isEmpty()?"还没有声音片段。完成一次监测后，在这里查看记录。":b.toString());
        renderEvidence();renderDigest();renderStats();adapter.notifyDataSetChanged();}
    private static String signed(int n){return (n>=0?"+":"")+n;}
    /** 最近一夜的摘要：磨牙段数与时长居首，附集中时段和与前一晚的对比。 */
    private void renderDigest(){
        digestBox.removeAllViews();
        if(nights.isEmpty()){
            digestBox.addView(text("还没有记录",15,MUTED));
            digestNote.setText("完成第一晚监听后，这里会给出当晚摘要。");
            return;
        }
        LocalDate latest=nights.firstKey(); List<Clip> list=nights.get(latest);
        int grind=0; long grindMs=0,totalMs=0; int[] bins=new int[8];
        for(Clip c:list){ totalMs+=c.millis; if(c.kind==1){ grind++; grindMs+=c.millis; bins[((c.time.getHour()+12)%24)/3]++; } }
        int peak=0,peakBin=-1; for(int i=0;i<8;i++) if(bins[i]>peak){ peak=bins[i]; peakBin=i; }
        long monitor=0; for(SessionRec s:sessionRecords) if(latest.equals(s.night)) monitor+=s.monitorMs;
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(metric("疑似磨牙",grind+" 段"),new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1); lp.leftMargin=dp(10);
        row.addView(metric("磨牙时长",duration(grindMs)),lp); digestBox.addView(row);
        StringBuilder note=new StringBuilder(latest.toString()).append(" 夜 · 共 ").append(list.size()).append(" 段 · ").append(duration(totalMs));
        if(monitor>0) note.append(" · 监听 ").append(compact(monitor));
        if(peakBin>=0) note.append("\n磨牙集中在 ")
            .append(String.format(Locale.CHINA,"%02d:00–%02d:00",(12+peakBin*3)%24,(15+peakBin*3)%24));
        LocalDate prev=nights.higherKey(latest);
        if(prev==null) note.append("\n还没有可对比的前一晚");
        else{
            int prevGrind=0; for(Clip c:nights.get(prev)) if(c.kind==1) prevGrind++;
            note.append("\n较前一晚 片段 ").append(signed(list.size()-nights.get(prev).size()))
                .append(" · 磨牙 ").append(signed(grind-prevGrind));
        }
        digestNote.setText(note.toString());
    }
    /** 声音分布铺在分析页：每次 displayNight 刷新，不再弹窗。 */
    private void renderStats(){
        if(statsBox==null)return;
        LinearLayout box=statsBox; box.removeAllViews();
        if(clips.isEmpty()) box.addView(text("还没有已保存的声音片段。完成一次监测后，再来查看分布。",16,MUTED));
        else {
            int[] counts=new int[4], bins=new int[8]; long[] lengths=new long[4]; long total=0;
            for(Clip c:clips){counts[c.kind]++;lengths[c.kind]+=c.millis;total+=c.millis;bins[((c.time.getHour()+12)%24)/3]++;}
            box.addView(text(night+" 夜   /   "+clips.size()+" 段   /   "+duration(total),16,MINT));
            box.addView(text("声音类型",21,INK)); box.addView(text("条形表示该类占全部已保存片段时长的比例。",13,MUTED));
            for(int i=0;i<4;i++){double share=total==0?0:(double)lengths[i]/total;statRow(box,(i<3?"疑似":"")+NAME[i],counts[i]+"段 · "+duration(lengths[i])+" · "+String.format(Locale.CHINA,"%.1f%%",100*share),share,MINT);}
            box.addView(text("片段出现时段",21,INK)); box.addView(text("每三小时一组，按片段开始时间计数。",13,MUTED));
            int peak=1;for(int n:bins)peak=Math.max(peak,n);
            for(int i=0;i<8;i++){int h=(12+i*3)%24;statRow(box,String.format(Locale.CHINA,"%02d:00–%02d:00",h,(h+3)%24),bins[i]+" 段",(double)bins[i]/peak,0xffaebcff);}
            box.addView(text("片段时长含触发前后的短暂留白，不代表实际发声或睡眠时长。没有片段不等于该时段一直安静。",13,MUTED));
            Map<Long,String> autoLines=readNoteLines();
            int humanTotal=0,changed=0; int[] confuse=new int[4];
            for(List<Clip> group:nights.values())for(Clip c:group)if(c.manual){
                humanTotal++;
                String line=autoLines.get(stampOf(c));
                if(line!=null){String[] p=line.split("\t",-1);
                    if(p.length>=2){int a=Arrays.asList(LABEL).indexOf(p[1]);if(a>=0 && a!=c.kind){changed++;confuse[a]++;}}}
            }
            box.addView(text("标签质量（全部夜晚）",21,INK));
            if(humanTotal==0) box.addView(text("还没有人工确认的片段。回听后点类型文字确认，这里会显示自动判定被推翻的比例。",13,MUTED));
            else{
                double rate=100.0*changed/humanTotal;
                box.addView(text("已人工确认 "+humanTotal+" 段 · 推翻自动判定 "+changed+" 段（"+String.format(Locale.CHINA,"%.1f%%",rate)+"）",15,INK));
                StringBuilder cf=new StringBuilder("被推翻的自动标签：");
                for(int i=0;i<4;i++)if(confuse[i]>0)cf.append(NAME[i]).append(" ").append(confuse[i]).append(" 段　");
                box.addView(text(cf.toString(),13,MUTED));
                box.addView(text(rate>50?"自动判定与人工分歧较大，训练请以人工标签为准。":rate>20?"自动判定可作参考，人工纠正仍必要。":"自动判定与人工较一致，可用它预标注再人工复核。",13,MINT));
            }
        }
    }
    private void statRow(LinearLayout box,String name,String value,double fraction,int color){
        box.addView(text(name+"    "+value,15,INK));android.widget.ProgressBar bar=new android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(1000);bar.setProgress((int)Math.round(1000*fraction));bar.setProgressTintList(android.content.res.ColorStateList.valueOf(color));bar.setContentDescription(name+" "+value);box.addView(bar,new LinearLayout.LayoutParams(-1,dp(8)));
    }
    private void release(){MediaPlayer p=player; player=null;playing=null;if(p!=null){p.release();adapter.notifyDataSetChanged();}}
    private void play(Clip c){if(busy())return;boolean same=playing!=null && playing.file.equals(c.file);release();if(same)return;
        MediaPlayer p=new MediaPlayer();player=p;playing=c;
        try{p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());p.setDataSource(c.file.getAbsolutePath());
            p.setOnPreparedListener(mp->{if(player!=mp)return;if(!visible || busy()){release();return;}mp.start();});
            p.setOnCompletionListener(mp->{if(player==mp)release();});p.setOnErrorListener((mp,w,e)->{if(player==mp){release();toast("无法播放此片段");}return true;});p.prepareAsync();adapter.notifyDataSetChanged();
        }catch(IOException | RuntimeException e){release();toast("无法播放此片段");}}
    private boolean filesLocked(){return busy() || permissionPending || fileWorking || exportName!=null;}
    private void selectForDelete(){
        if(filesLocked() || shown.isEmpty())return;
        LocalDate day=night; List<Clip> options=new ArrayList<>(shown); String[] labels=new String[options.size()];
        for(int i=0;i<labels.length;i++){Clip c=options.get(i);labels[i]=CLOCK.format(c.time)+" · "+NAME[c.kind]+" · "+duration(c.millis);}
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(day+" 夜 · 仅删除本夜片段")
            .setMultiChoiceItems(labels,null,(d,i,on)->updateSelection((AlertDialog)d))
            .setNeutralButton("全选",null).setNegativeButton("取消",null).setPositiveButton("下一步",(d,w)->{
                if(filesLocked() || !day.equals(night))return;
                ListView list=((AlertDialog)d).getListView(); List<Clip> selected=new ArrayList<>();
                for(int i=0;i<options.size();i++)if(list.isItemChecked(i))selected.add(options.get(i));
                confirmDelete(day,selected);
            }).create();
        selectionDialog=dialog;dialog.setOnDismissListener(d->selectionDialog=null);dialog.show();updateSelection(dialog);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{ListView list=dialog.getListView();boolean all=list.getCheckedItemCount()!=options.size();
            for(int i=0;i<options.size();i++)list.setItemChecked(i,all);updateSelection(dialog);});
    }
    private void updateSelection(AlertDialog dialog){ListView list=dialog.getListView();int count=list.getCheckedItemCount();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(count>0 && !filesLocked());
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setText(count==list.getCount()?"取消全选":"全选");}
    private void applyFilter(){
        List<Clip> out=new ArrayList<>();
        for(Clip c:clips){
            if(filterMark==-3 && !c.manual && !c.starred)continue;
            if(filterMark==-1 && (c.manual||c.starred))continue;
            if(filterMark>=0 && (!c.manual || c.kind!=filterMark))continue;
            if(!filterTimes[((c.time.getHour()+12)%24)/3])continue;
            out.add(c);
        }
        shown=out;
    }
    /** 一键星标：最快的人工标记方式，配合「只看我标记的」使用。 */
    private void toggleStar(Clip c){
        if(filesLocked())return;
        boolean next=!c.starred;
        c.starred=next; stars.put(stampOf(c),next);
        appendFlag("stars.tsv",stampOf(c)+"\t"+next);
        displayNight(); toast(next?"已标记这段":"已取消标记");
    }
    /** 人工确认类型：写入 marks.tsv，统计与摘要按人工结果计算。 */
    private void markClip(Clip c,View anchor){
        if(filesLocked())return;
        PopupMenu menu=new PopupMenu(this,anchor);
        final String[] names={"鼾声","磨牙","人声","其他"};
        String basis=notes.get(stampOf(c));
        menu.getMenu().add(0,20,0,c.starred?"★ 取消标记":"★ 标记这段（最快）");
        for(int i=0;i<4;i++)menu.getMenu().add(0,i+10,i+1,(c.manual&&c.kind==i?"✓ ":"")+"确认是"+names[i]);
        menu.getMenu().add(0,9,5,c.manual?"取消人工分类":"设为未分类");
        menu.setOnMenuItemClickListener(item->{
            if(filesLocked())return true;
            int id=item.getItemId();
            if(id==20){
                boolean next=!c.starred; c.starred=next; stars.put(stampOf(c),next);
                appendFlag("stars.tsv",stampOf(c)+"\t"+next); displayNight();
                toast(next?"已标记这段":"已取消标记"); return true;
            }
            if(id==9){marks.put(stampOf(c),-1);appendFlag("marks.tsv",stampOf(c)+"\t-1");toast("已取消人工分类");}
            else{marks.put(stampOf(c),id-10);appendFlag("marks.tsv",stampOf(c)+"\t"+(id-10));toast("已确认为「"+names[id-10]+"」"+(basis==null?"":" · 原判定 "+basis));}
            scan();return true;
        });
        menu.show();
    }
    private void editFilter(){
        LinearLayout box=column(); box.setPadding(dp(20),dp(12),dp(20),dp(4));
        box.addView(text("标记筛选",15,INK));
        final int[] choice={filterMark};
        final int[] vals={-2,-3,0,1,-1};
        String[] opts={"全部","只看我标记的","只看我标记的鼾声","只看我标记的磨牙","只看未标记"};
        RadioGroup rg=new RadioGroup(this);
        for(int i=0;i<opts.length;i++){
            RadioButton rb=new RadioButton(this); rb.setText(opts[i]); rb.setTextColor(INK);
            rb.setChecked(vals[i]==choice[0]); rb.setId(i+1); rg.addView(rb);
        }
        rg.setOnCheckedChangeListener((g,id)->{if(id>0)choice[0]=vals[id-1];});
        box.addView(rg);
        box.addView(text("时间段（每 3 小时，可多选）",15,INK));
        final CheckBox[] tbs=new CheckBox[8];
        for(int i=0;i<8;i++){
            tbs[i]=new CheckBox(this); tbs[i].setText(String.format(Locale.CHINA,"%02d:00–%02d:00",(12+i*3)%24,(15+i*3)%24));
            tbs[i].setTextColor(INK); tbs[i].setChecked(filterTimes[i]); box.addView(tbs[i]);
        }
        LinearLayout btns=new LinearLayout(this); btns.setOrientation(LinearLayout.HORIZONTAL);
        Button all=button("全选时间"), none=button("清空时间"); styleSecondary(all); styleSecondary(none);
        all.setOnClickListener(v->{for(CheckBox b:tbs)b.setChecked(true);});
        none.setOnClickListener(v->{for(CheckBox b:tbs)b.setChecked(false);});
        btns.addView(all,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams np=new LinearLayout.LayoutParams(0,-2,1); np.leftMargin=dp(8); btns.addView(none,np);
        box.addView(btns);
        android.widget.ScrollView scroll=new android.widget.ScrollView(this); scroll.addView(box);
        new AlertDialog.Builder(this).setTitle("筛选片段").setView(scroll)
            .setPositiveButton("应用",(d,w)->{
                filterMark=choice[0];
                for(int i=0;i<8;i++)filterTimes[i]=tbs[i].isChecked();
                saveFilter();displayNight();
            })
            .setNeutralButton("重置",(d,w)->{
                filterMark=-2; for(int i=0;i<8;i++)filterTimes[i]=true;
                saveFilter();displayNight();
            })
            .setNegativeButton("取消",null).show();
    }
    private void confirmDelete(LocalDate day,List<Clip> selected){
        if(filesLocked() || selected.isEmpty() || !Objects.equals(day,night))return;
        deleteDialog=new AlertDialog.Builder(this).setTitle("删除声音片段？")
            .setMessage("将删除 "+day+" 夜的 "+selected.size()+" 个片段。删除后无法恢复。")
            .setNegativeButton("保留",null).setPositiveButton("删除",(d,w)->{
                if(filesLocked() || !day.equals(night))return;
                release();fileWorking=true;render();fileWorker.execute(()->{
                    int ok=0;for(Clip c:selected){try{if(c.file.delete())ok++;}catch(SecurityException ignored){}}
                    finishFileTask("已删除 "+ok+" 个片段"+(ok==selected.size()?"":"，失败或已不存在："+(selected.size()-ok)+" 个"),true);
                });}).create();deleteDialog.setOnDismissListener(d->deleteDialog=null);deleteDialog.show();
    }
    private void confirmDeleteAll(){
        if(filesLocked())return;
        int all=0;for(List<Clip> l:nights.values())all+=l.size();
        boolean hasLog=new File(getFilesDir(),"sessions.tsv").exists() || new File(getFilesDir(),"notes.tsv").exists()
            || new File(getFilesDir(),"marks.tsv").exists() || new File(getFilesDir(),"stars.tsv").exists();
        if(all==0 && !hasLog){toast("没有录音或账本可清理");return;}
        new AlertDialog.Builder(this).setTitle("清空全部录音？")
            .setMessage("当前共 "+nights.size()+" 个夜晚、"+all+" 个片段。\n批量删除只作用于当前选中的夜晚，这里会清除所有夜晚。操作不可恢复。")
            .setNegativeButton("取消",null)
            .setNeutralButton("仅删录音",(d,w)->wipe(false))
            .setPositiveButton("录音和账本",(d,w)->wipe(true))
            .show();
    }
    private void wipe(boolean logToo){
        if(filesLocked())return;
        release();fileWorking=true;render();
        fileWorker.execute(()->{
            File dir=new File(getFilesDir(),"clips");File[] all=dir.listFiles();
            int ok=0,fail=0;
            if(all!=null)for(File f:all)if(FILE.matcher(f.getName()).matches()){
                try{if(f.delete())ok++;else fail++;}catch(SecurityException e){fail++;}
            }
            int logState=0;
            if(logToo){boolean logOk=true;
                for(String n:new String[]{"sessions.tsv","notes.tsv","marks.tsv","stars.tsv"}){
                    File f=new File(getFilesDir(),n); if(f.exists() && !f.delete())logOk=false;
                }
                logState=logOk?1:2;}
            finishFileTask("已清空 "+ok+" 个片段"+(fail>0?"，"+fail+" 个失败":"")
                +(logState==1?"，账本已清除":logState==2?"，账本清除失败":"，账本保留"),true);
        });
    }
    private void finishFileTask(String result,boolean refresh){main.post(()->{
        fileWorking=false;exportClips=null;if(refresh)fileRevision++;
        Toast.makeText(getApplicationContext(),result,Toast.LENGTH_LONG).show();
        if(visible && !isDestroyed())render();
    });}
    private void chooseDestination(Clip c){
        if(filesLocked())return;
        datasetExport=false;
        exportName=c.file.getName();Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("audio/wav").putExtra(Intent.EXTRA_TITLE,exportName);
        try{startActivityForResult(intent,EXPORT_WAV);}catch(RuntimeException e){exportName=null;toast("无法打开保存位置选择器");}render();
    }
    /** 导出片段为标准训练集 ZIP：先选夜晚与标签范围，再选保存位置。 */
    private void prepareDatasetExport(){
        if(filesLocked())return;
        int total=0; for(List<Clip> l:nights.values())total+=l.size();
        if(total==0){toast("还没有可导出的片段");return;}
        // 第一步：按夜晚勾选（默认全选）
        LocalDate[] days=nights.keySet().toArray(new LocalDate[0]);
        String[] dayNames=new String[days.length];
        for(int i=0;i<days.length;i++)dayNames[i]=days[i]+" 夜 · "+nights.get(days[i]).size()+" 段";
        boolean[] checked=new boolean[days.length]; Arrays.fill(checked,true);
        AlertDialog dayDialog=new AlertDialog.Builder(this).setTitle("导出① 选择夜晚（可多选）")
            .setMultiChoiceItems(dayNames,checked,(d,i,on)->{})
            .setNeutralButton("全选/全不选",null).setNegativeButton("取消",null)
            .setPositiveButton("下一步",(d,w)->{
                ListView lv=((AlertDialog)d).getListView();
                final List<Clip> picked=new ArrayList<>();
                for(int i=0;i<days.length;i++)if(lv.isItemChecked(i))picked.addAll(nights.get(days[i]));
                if(picked.isEmpty()){toast("至少选一个夜晚");return;}
                chooseExportScope(picked);
            }).create();
        dayDialog.setOnDismissListener(d->{});dayDialog.show();
        dayDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
            ListView lv=dayDialog.getListView();boolean all=lv.getCheckedItemCount()!=days.length;
            for(int i=0;i<days.length;i++)lv.setItemChecked(i,all);
        });
    }
    /** 第二步：在勾选的夜晚里按标签/标记范围再筛。 */
    private void chooseExportScope(final List<Clip> picked){
        String[] scopes={"全部片段","只看我标记的","只看未标记的","只看磨牙","只看星标"};
        final int[] scope={0};
        new AlertDialog.Builder(this).setTitle("导出② 筛选范围")
            .setSingleChoiceItems(scopes,0,(d,i)->scope[0]=i)
            .setNegativeButton("取消",null)
            .setPositiveButton("下一步",(d,w)->{
                List<Clip> out=new ArrayList<>();
                for(Clip c:picked){
                    switch(scope[0]){
                        case 1: if(!c.manual && !c.starred)continue; break;
                        case 2: if(c.manual||c.starred)continue; break;
                        case 3: if(c.kind!=1)continue; break;
                        case 4: if(!c.starred)continue; break;
                        default: break;
                    }
                    out.add(c);
                }
                if(out.isEmpty()){toast("这个范围内没有片段");return;}
                confirmExport(out);
            }).show();
    }
    /** 第三步：确认数量并选保存位置。 */
    private void confirmExport(final List<Clip> picked){
        int manual=0;for(Clip c:picked)if(c.manual)manual++;
        new AlertDialog.Builder(this).setTitle("导出训练数据集")
            .setMessage("打包 "+picked.size()+" 个片段，其中已人工确认 "+manual+" 个。\n\nZIP 内含：manifest.tsv（每条片段的标签与来源）、notes.tsv（自动判定特征）、marks.tsv（人工标签）、stars.tsv（星标）、sessions.tsv（监听账本）、clips/（WAV 原文）。\n\n不上传、不联网，仅在本机打包后由你选择保存位置。")
            .setPositiveButton("选择保存位置",(d,w)->{
                exportName="nightear-dataset-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmm",Locale.CHINA).format(new Date())+".zip";
                exportClips=new ArrayList<>(picked);
                datasetExport=true;
                Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/zip").putExtra(Intent.EXTRA_TITLE,exportName);
                try{startActivityForResult(intent,EXPORT_DATASET);}catch(RuntimeException e){exportName=null;exportClips=null;datasetExport=false;toast("无法打开保存位置选择器");}
                render();
            }).setNegativeButton("取消",(d,w)->exportClips=null).show();
    }
    /** 从系统文件选择器导入 .model 文件，替换自定义模型。 */
    private void importModel(){
        if(filesLocked())return;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*").putExtra(Intent.EXTRA_TITLE,"grind.model");
        try{startActivityForResult(intent,IMPORT_MODEL);}catch(RuntimeException e){toast("无法打开文件选择器");}
    }
    private void finishImportModel(Uri src){
        fileWorking=true;render();
        fileWorker.execute(()->{
            File dest=new File(getFilesDir(),ModelInfer.CUSTOM);
            File tmp=new File(getFilesDir(),".model-tmp");
            boolean ok=false;
            try(InputStream in=getContentResolver().openInputStream(src);FileOutputStream out=new FileOutputStream(tmp)){
                if(in==null)throw new IOException();
                byte[] b=new byte[16384];int n;
                while((n=in.read(b))!=-1)out.write(b,0,n);
                out.getFD().sync();
                // 校验：能加载成功才替换
                if(ModelInfer.loadFile(tmp)==null)throw new IOException("bad model");
                ok=tmp.renameTo(dest);
                if(!ok){if(dest.exists())dest.delete();ok=tmp.renameTo(dest);}
            }catch(Exception e){ok=false;tmp.delete();}
            final boolean done=ok;
            finishFileTask(done?"模型已导入，重启推理即可生效":"模型文件无效或导入失败",false);
        });
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==IMPORT_MODEL){
            if(result==RESULT_OK && data!=null && data.getData()!=null)finishImportModel(data.getData());
            return;
        }
        if(request!=EXPORT_WAV && request!=EXPORT_DATASET)return;
        boolean dataset=request==EXPORT_DATASET;
        String name=exportName;exportName=null;
        if(result==RESULT_CANCELED){datasetExport=false;render();return;}
        Uri dest=data==null?null:data.getData();
        if(result!=RESULT_OK || dest==null || !"content".equals(dest.getScheme()) || name==null || filesLocked()){
            toast("无法导出，请重新选择");datasetExport=false;render();return;}
        if(dataset){fileWorking=true;render();writeDataset(dest);return;}
        if(!FILE.matcher(name).matches()){toast("文件名无效，请重新选择");render();return;}
        File source=new File(new File(getFilesDir(),"clips"),name);fileWorking=true;render();
        fileWorker.execute(()->{
            try(InputStream in=new FileInputStream(source);OutputStream out=getContentResolver().openOutputStream(dest,"wt")){
                if(out==null)throw new IOException();byte[] buffer=new byte[32768];int n;
                while((n=in.read(buffer))!=-1)out.write(buffer,0,n);
            }catch(IOException | RuntimeException e){finishFileTask("导出失败，目标文件可能不完整；原片段未修改。",false);return;}
            finishFileTask("已导出 "+name,false);
        });
    }
    /** 后台写 ZIP，全程流式，不整包载入内存。 */
    private void writeDataset(Uri dest){
        fileWorker.execute(()->{
            int total=0;
            try(OutputStream raw=getContentResolver().openOutputStream(dest,"wt")){
                if(raw==null)throw new IOException();
                try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(raw))){
                    StringBuilder m=new StringBuilder("clip_id\ttime\tnight\tduration_ms\tauto_label\thuman_label\tfinal_label\tlabel_source\tstarred\tactive_s\tlow_ratio\tpitch_ratio\thigh_ratio\tvolume_cv\tmodel_p\tfile\n");
                    Map<Long,String> noteLines=readNoteLines();
                    List<Clip> all=exportClips!=null?new ArrayList<>(exportClips):new ArrayList<>();
                    if(exportClips==null)for(List<Clip> l:nights.values())all.addAll(l);
                    Collections.sort(all,(a,b)->Long.compare(stampOf(a),stampOf(b)));
                    for(Clip c:all){
                        if(Thread.currentThread().isInterrupted())return;
                        long id=stampOf(c); total++;
                        String auto=LABEL[c.autoKind],human=c.manual?LABEL[c.kind]:"",finalL=LABEL[c.kind];
                        String src=c.manual?"human":"auto";
                        String active="",low="",pitch="",high="",cv="";
                        String rawNote=noteLines.get(id);
                        if(rawNote!=null){String[] p=rawNote.split("\t",-1);if(p.length>=7){
                            try{active=String.format(Locale.CHINA,"%.2f",Long.parseLong(p[2])*0.02);}catch(NumberFormatException ignored){}
                            low=p[3];pitch=p[4];high=p[5];cv=p[6];}}
                        m.append(id).append('\t')
                         .append(c.time.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)).append('\t')
                         .append(nightKey(c.time)).append('\t').append(c.millis).append('\t')
                         .append(auto).append('\t').append(human).append('\t').append(finalL).append('\t')
                         .append(src).append('\t').append(c.starred).append('\t')
                         .append(active).append('\t').append(low).append('\t').append(pitch).append('\t')
                         .append(high).append('\t').append(cv).append('\t')
                         .append(c.modelP>=0?String.format(Locale.US,"%.4f",c.modelP):"").append('\t')
                         .append(c.file.getName()).append('\n');
                        zip.putNextEntry(new ZipEntry("clips/"+c.file.getName()));
                        try(InputStream in=new FileInputStream(c.file)){byte[] buf=new byte[32768];int n;while((n=in.read(buf))!=-1)zip.write(buf,0,n);}
                        zip.closeEntry();
                    }
                    addEntry(zip,"manifest.tsv",m.toString().getBytes(StandardCharsets.UTF_8));
                    for(String tsv:new String[]{"notes.tsv","marks.tsv","stars.tsv","sessions.tsv"}){
                        File f=new File(getFilesDir(),tsv);
                        if(f.exists())addEntry(zip,tsv,readBytes(f));
                    }
                    addEntry(zip,"FIELDS.txt",("manifest.tsv 字段说明\n"
                        +"clip_id  片段编号（毫秒时间戳，与文件名前缀一致，可跨表关联）\n"
                        +"time     片段起始时间（ISO 8601，带时区）\n"
                        +"night    所属夜晚（当日 12:00 至次日 12:00 归为同一夜）\n"
                        +"duration_ms  片段时长（毫秒）\n"
                        +"auto_label   App 自动判定：snore/grind/voice/other\n"
                        +"human_label  人工确认标签；空表示未标记\n"
                        +"final_label   训练用标签：有人工确认则取人工，否则取自动\n"
                        +"label_source  human=人工确认 / auto=仅自动判定\n"
                        +"starred   是否星标 true/false\n"
                        +"active_s  响声时长（秒）\n"
                        +"low_ratio / pitch_ratio / high_ratio  低频、浊音、高频宽带帧占比（%）\n"
                        +"volume_cv  音量波动系数\n"
                        +"model_p   端侧模型磨牙概率（0~1，空=未推理）\n"
                        +"file      clips/ 目录内的 WAV 文件名\n\n"
                        +"训练建议：优先用 human_label 非空且 label_source=human 的样本作金标；\n"
                        +"按 night 划分训练集与测试集，避免同夜片段同时出现在两边造成虚高。\n").getBytes(StandardCharsets.UTF_8));
                }
            }catch(IOException | RuntimeException e){finishFileTask("导出失败，请检查存储空间；原片段未修改。",false);return;}
            final int n=total;
            finishFileTask("已导出 "+n+" 个片段的训练数据集",false);
        });
    }
    private static String nightKey(ZonedDateTime t){
        LocalDate d=t.toLocalDate(); if(t.getHour()<12)d=d.minusDays(1); return d.toString();
    }
    private Map<Long,String> readNoteLines(){
        Map<Long,String> out=new HashMap<>();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(new File(getFilesDir(),"notes.tsv")),StandardCharsets.UTF_8))){
            String line;while((line=r.readLine())!=null){int i=line.indexOf('\t');if(i>0)try{out.put(Long.parseLong(line.substring(0,i)),line);}catch(NumberFormatException ignored){}}
        }catch(IOException ignored){}
        return out;
    }
    private static byte[] readBytes(File f)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=new FileInputStream(f)){byte[] b=new byte[32768];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}return out.toByteArray();
    }
    private static void addEntry(ZipOutputStream zip,String name,byte[] data)throws IOException{
        zip.putNextEntry(new ZipEntry(name));zip.write(data);zip.closeEntry();
    }
    private final class ClipAdapter extends BaseAdapter{
        public int getCount(){return shown.size();} public Clip getItem(int i){return shown.get(i);} public long getItemId(int i){return i;}
        public View getView(int i,View recycled,ViewGroup parent){
            Clip c=getItem(i);LinearLayout row=new LinearLayout(MainActivity.this);row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(12),dp(7),dp(10),dp(7));row.setBackground(pill(PANEL,14));
            View stripe=new View(MainActivity.this);stripe.setBackgroundColor(KIND_COLOR[c.manual?c.kind:c.autoKind]);
            LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(dp(4),dp(40));sp.rightMargin=dp(10);row.addView(stripe,sp);
            LinearLayout info=column();
            info.addView(text(CLOCK.format(c.time)+" · "+duration(c.millis)+(c.starred?" ★":""),12,MUTED));
            // 一行三个来源标签：规则自动 / 模型推理 / 人工标注，颜色区分，点「人」标签可改标注
            LinearLayout tri=new LinearLayout(MainActivity.this);tri.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams gap=new LinearLayout.LayoutParams(-2,-2);gap.leftMargin=dp(4);
            tri.addView(tagChip("自 "+NAME[c.autoKind],KIND_COLOR[c.autoKind]));
            String modelTag=c.modelP<0?"模 —":(c.modelP>=0.5f?"模 磨牙"+Math.round(c.modelP*100)+"%":"模 其他");
            tri.addView(tagChip(modelTag,c.modelP>=0.5f?WARN:MUTED),gap);
            TextView humanChip=tagChip(c.manual?"人 "+NAME[c.kind]:"人 未标",c.manual?MINT:MUTED);
            humanChip.setOnClickListener(v->{if(!filesLocked())markClip(c,v);});
            tri.addView(humanChip,gap);
            info.addView(tri);
            row.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            Button listen=miniButton(playing!=null && playing.file.equals(c.file)?"停止":"回听"),more=miniButton("更多");
            listen.setEnabled(!filesLocked());more.setEnabled(!filesLocked());listen.setOnClickListener(v->{if(!filesLocked())play(c);});
            more.setOnClickListener(v->{if(filesLocked())return;LocalDate day=night;PopupMenu menu=new PopupMenu(MainActivity.this,more);
                menu.getMenu().add(0,1,0,"导出 WAV…");menu.getMenu().add(0,3,1,"标记 / 确认类型…");menu.getMenu().add(0,2,2,"删除片段…");
                menu.setOnMenuItemClickListener(item->{if(!filesLocked() && Objects.equals(day,night)){if(item.getItemId()==1)chooseDestination(c);else if(item.getItemId()==3)markClip(c,more);else confirmDelete(day,Collections.singletonList(c));}return true;});menu.show();});
            row.addView(listen);
            LinearLayout.LayoutParams mp=new LinearLayout.LayoutParams(-2,-2);mp.leftMargin=dp(8);
            row.addView(more,mp);return row;}}
    private int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);} private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private GradientDrawable pill(int color,int radius){GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;}
    private void styleSecondary(Button b){b.setBackground(pill(PANEL2,12));b.setTextColor(INK);b.setAllCaps(false);b.setTextSize(14);b.setMinimumHeight(dp(44));}
    private TextView tagChip(String s,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(11);
        t.setTextColor(color);t.setBackground(pill(PANEL2,6));t.setPadding(dp(5),dp(1),dp(5),dp(1));return t;}
    private Button miniButton(String s){Button b=button(s);b.setTextSize(12);b.setBackground(pill(PANEL2,10));b.setTextColor(INK);
        b.setMinWidth(dp(50));b.setMinimumWidth(dp(50));b.setMinHeight(dp(34));b.setMinimumHeight(dp(34));b.setPadding(dp(8),0,dp(8),0);return b;}
    private TextView text(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextColor(color);t.setTextSize(size);t.setPadding(0,dp(4),0,dp(4));if(size>=20)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    private Button button(String s){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setMinWidth(dp(48));b.setMinimumWidth(dp(48));return b;}
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
}
