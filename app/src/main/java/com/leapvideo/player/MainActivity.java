package com.leapvideo.player;

import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.text.TextUtils;
import android.util.Log;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.Locale;
import java.util.concurrent.*;

public final class MainActivity extends Activity implements FisheyeView.Listener {
    private static final int ACCENT = Color.rgb(82,215,175), BG = Color.rgb(20,23,26);
    private static final String[] LENS_NAMES = {"前方", "后方", "左侧", "右侧"};
    private static final float[] SPEED_VALUES = {.5f, .75f, 1f, 1.25f, 1.5f, 2f};
    private String[] speedLabels;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService importer = Executors.newSingleThreadExecutor();
    private final ExecutorService srExecutor = Executors.newSingleThreadExecutor();
    private final MultiFrameEnhancer multiFrame = new MultiFrameEnhancer();
    private final java.util.concurrent.atomic.AtomicInteger srGeneration = new java.util.concurrent.atomic.AtomicInteger();
    private Future<?> srFuture;
    private volatile boolean srComputing;
    private SharedPreferences prefs;
    private FisheyeView video;
    private MediaPlayer player;
    private Surface outputSurface;
    private File currentFile;
    private String currentName = "";
    private volatile String pendingStatus = "";
    private boolean ready, loading, seeking, foreground, resumeOnForeground, destroyed, rawVideo;
    private boolean autoPlayOnPrepare = true;
    private int fps = 25, importedFps = 25, resumePosition, speedIndex = 2;
    private float appliedSpeed = 1f;
    private LinearLayout root;
    private TextView fileLabel, timeCurrent, timeTotal, status, speedButton;
    private ImageButton playButton, openButton, settingsButton, gridButton;
    private ImageButton orientationButton;
    private TextView title;
    private ToggleButton modeButton;
    private SeekBar timeline;
    private FrameLayout stage;
    private LinearLayout empty, busy;
    private final TextView[] lensButtons = new TextView[4];
    private LensLabels lensLabels;
    private RecordingLibrary library;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("player", MODE_PRIVATE);
        speedLabels = getResources().getStringArray(R.array.speed_labels);
        speedIndex = speedIndexFor(prefs.getFloat("playbackSpeed", 1f));
        fps = prefs.getInt("fps", 25);
        if(state!=null) autoPlayOnPrepare=state.getBoolean("playWhenReady",true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
        updateSpeedButton();
        for (int i=0;i<4;i++) video.lenses[i].load(prefs, i);
        video.detailEnabled = prefs.getBoolean("detailEnabled",true);
        video.clarityEnabled = prefs.getBoolean("clarityEnabled",true);
        video.multiFrameEnabled = false;
        video.aiEnabled = prefs.getBoolean("aiEnabled",true);
        video.preserveDetail = prefs.getBoolean("preserveDetail",true);
        float savedStrength = prefs.getFloat("detailStrength",.65f);
        if (!prefs.getBoolean("clarityV2",false) && Math.abs(savedStrength-.45f)<.01f) savedStrength = .65f;
        video.detailStrength = FisheyeView.clamp(savedStrength,0,1);
        video.projectionMode = Math.max(0,Math.min(2,prefs.getInt("projectionMode",0)));
        video.corrected = prefs.getBoolean("corrected", true);
        modeButton.setChecked(video.corrected);
        selected(prefs.getInt("selected", -1));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        root.requestApplyInsets();
        if (getIntent().getData() != null) importVideo(getIntent().getData());
        else {
            File saved = new File(getFilesDir(), "video/current.mp4");
            if (saved.exists()) {
                currentFile = saved; currentName = prefs.getString("name", "视频");
                rawVideo = prefs.getBoolean("rawVideo", false); importedFps=prefs.getInt("importedFps",25);
                resumePosition = prefs.getInt("position", 0);
                empty.setVisibility(View.GONE); startPlayer();
            }
        }
        handler.post(tick);
        if(getIntent().getData()==null && ((getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK)==Configuration.UI_MODE_TYPE_CAR
                || getPackageManager().hasSystemFeature("android.hardware.type.automotive"))) {
            autoPlayOnPrepare=false; handler.post(this::openLibrary);
        }
    }

    private void buildUi() {
        root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(BG);
        setContentView(root);
        LinearLayout toolbar = row(); toolbar.setPadding(dp(8),0,dp(8),0);
        title = text("四目视界", 17, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        toolbar.addView(title, new LinearLayout.LayoutParams(0,dp(52),1));
        gridButton = icon(android.R.drawable.ic_menu_view, "四目总览", v -> selected(-1)); toolbar.addView(gridButton);
        modeButton = new ToggleButton(this); modeButton.setTextOn("校正"); modeButton.setTextOff("原始");
        modeButton.setTextSize(13); modeButton.setTextColor(Color.WHITE);
        modeButton.setContentDescription("鱼眼校正"); modeButton.setTooltipText("鱼眼校正");
        toolbar.addView(modeButton,new LinearLayout.LayoutParams(dp(60),dp(44)));
        modeButton.setOnCheckedChangeListener((button, checked) -> {
            video.corrected = checked; video.requestRender();
            if(checked && !video.superResActive) scheduleMultiFrame();
            if(lensLabels!=null) lensLabels.invalidate(); saveSettings();
        });
        orientationButton=icon(android.R.drawable.ic_menu_always_landscape_portrait, "屏幕方向", this::orientationMenu);
        toolbar.addView(orientationButton);
        settingsButton = icon(android.R.drawable.ic_menu_manage, "校正参数", v -> settings()); toolbar.addView(settingsButton);
        openButton = icon(android.R.drawable.ic_menu_add, "打开视频", v -> openLibrary()); toolbar.addView(openButton);
        root.addView(toolbar);
        fileLabel = text("未选择视频", 12, Color.rgb(166,175,181));
        fileLabel.setSingleLine(true); fileLabel.setEllipsize(TextUtils.TruncateAt.MIDDLE); fileLabel.setPadding(dp(16),0,dp(16),0);
        root.addView(fileLabel,new LinearLayout.LayoutParams(-1,dp(28)));

        stage = new FrameLayout(this); stage.setBackgroundColor(Color.rgb(6,8,9));
        video = new FisheyeView(this,this); video.setId(View.generateViewId());
        stage.addView(video,new FrameLayout.LayoutParams(-1,-1));
        lensLabels = new LensLabels(); stage.addView(lensLabels,new FrameLayout.LayoutParams(-1,-1));
        empty = new LinearLayout(this); empty.setOrientation(LinearLayout.VERTICAL); empty.setGravity(Gravity.CENTER);
        Button open = new Button(this); open.setText("录像库"); open.setTextSize(15);
        open.setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.ic_menu_add,0,0,0);
        open.setOnClickListener(v -> openLibrary()); empty.addView(open,new LinearLayout.LayoutParams(-2,dp(52)));
        stage.addView(empty,new FrameLayout.LayoutParams(-1,-1));
        busy = new LinearLayout(this); busy.setOrientation(LinearLayout.VERTICAL); busy.setGravity(Gravity.CENTER);
        busy.setBackgroundColor(0xE614171A); busy.setClickable(true);
        busy.addView(new ProgressBar(this),new LinearLayout.LayoutParams(dp(40),dp(40)));
        status = text("正在读取视频",14,Color.WHITE); status.setPadding(dp(20),dp(16),dp(20),0);
        busy.addView(status); busy.setVisibility(View.GONE); stage.addView(busy,new FrameLayout.LayoutParams(-1,-1));
        root.addView(stage,new LinearLayout.LayoutParams(-1,0,1));

        LinearLayout selector = row(); selector.setPadding(dp(8),dp(4),dp(8),0);
        for (int i=0;i<4;i++) {
            final int lens=i; TextView tab=text(LENS_NAMES[i],13,Color.WHITE);
            tab.setGravity(Gravity.CENTER); tab.setContentDescription("放大"+LENS_NAMES[i]);
            tab.setOnClickListener(v -> selected(lens));
            selector.addView(tab,new LinearLayout.LayoutParams(0,dp(40),1)); lensButtons[i]=tab;
        }
        root.addView(selector);
        LinearLayout transport=row(); transport.setPadding(dp(4),0,dp(8),dp(4));
        playButton=icon(android.R.drawable.ic_media_play,"播放",v -> togglePlay()); transport.addView(playButton);
        timeCurrent=text("00:00",12,Color.WHITE); timeCurrent.setGravity(Gravity.CENTER);
        transport.addView(timeCurrent,new LinearLayout.LayoutParams(dp(46),dp(44)));
        timeline=new SeekBar(this); timeline.setMax(1000); timeline.setEnabled(false);
        transport.addView(timeline,new LinearLayout.LayoutParams(0,dp(44),1));
        timeTotal=text("00:00",12,0xFFABB5BD); timeTotal.setGravity(Gravity.CENTER);
        transport.addView(timeTotal,new LinearLayout.LayoutParams(dp(44),dp(44)));
        speedButton=text(speedLabels[speedIndex],13,Color.WHITE);
        speedButton.setGravity(Gravity.CENTER); speedButton.setTypeface(null,Typeface.BOLD);
        speedButton.setContentDescription("播放倍速"); speedButton.setTooltipText("播放倍速");
        android.util.TypedValue speedBg=new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,speedBg,true);
        speedButton.setBackgroundResource(speedBg.resourceId);
        speedButton.setOnClickListener(this::speedMenu);
        transport.addView(speedButton,new LinearLayout.LayoutParams(dp(48),dp(44)));
        root.addView(transport);
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            boolean wasPlaying;
            @Override public void onStartTrackingTouch(SeekBar bar) {
                cancelMultiFrame(true);
                seeking=true; wasPlaying=ready && player.isPlaying();
                if(wasPlaying) player.pause();
            }
            @Override public void onProgressChanged(SeekBar bar,int value,boolean fromUser) {
                if(fromUser && ready) timeCurrent.setText(formatTime(player.getDuration()*(long)value/1000));
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                seeking=false;
                if(ready) {
                    video.notifySeek();
                    player.seekTo(player.getDuration()*(long)bar.getProgress()/1000,MediaPlayer.SEEK_CLOSEST);
                    if(wasPlaying) startPlayback();
                }
                updatePlayButton();
            }
        });
        arrangeUi();
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        arrangeUi();
        video.requestRender(); lensLabels.invalidate();
    }

    private void detach(View view) {
        if(view.getParent() instanceof android.view.ViewGroup parent) parent.removeView(view);
    }

    private void arrangeUi() {
        boolean landscape=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        for(View view:new View[]{title,gridButton,modeButton,orientationButton,settingsButton,openButton,
                fileLabel,playButton,timeCurrent,timeline,timeTotal,speedButton}) detach(view);
        for(View view:lensButtons) detach(view);
        // Keep the video surface attached across rotation so playback and the GL context survive.
        for(int i=root.getChildCount()-1;i>=0;i--) if(root.getChildAt(i)!=stage) root.removeViewAt(i);
        root.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if(landscape) {
            stage.setLayoutParams(new LinearLayout.LayoutParams(0,-1,1));
            ScrollView scroll=new ScrollView(this); scroll.setFillViewport(true);
            root.addView(scroll,new LinearLayout.LayoutParams(dp(176),-1));
            LinearLayout panel=new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL);
            panel.setPadding(dp(8),dp(4),dp(8),dp(4)); scroll.addView(panel);
            panel.addView(title,new LinearLayout.LayoutParams(-1,dp(28)));
            fileLabel.setPadding(0,0,0,0); panel.addView(fileLabel,new LinearLayout.LayoutParams(-1,dp(24)));
            View[] tools={gridButton,modeButton,orientationButton,settingsButton,openButton,speedButton};
            for(int i=0;i<2;i++) {
                LinearLayout line=row(); panel.addView(line);
                for(int j=0;j<3;j++) {
                    int index=i*3+j;
                    View tool=index<tools.length ? tools[index] : new View(this);
                    line.addView(tool,new LinearLayout.LayoutParams(0,dp(44),1));
                }
            }
            for(int i=0;i<2;i++) {
                LinearLayout line=row(); panel.addView(line);
                for(int j=0;j<2;j++) line.addView(lensButtons[i*2+j],new LinearLayout.LayoutParams(0,dp(40),1));
            }
            LinearLayout transport=row(); panel.addView(transport);
            transport.addView(playButton,new LinearLayout.LayoutParams(dp(44),dp(44)));
            transport.addView(timeCurrent,new LinearLayout.LayoutParams(0,dp(44),1));
            transport.addView(timeTotal,new LinearLayout.LayoutParams(0,dp(44),1));
            panel.addView(timeline,new LinearLayout.LayoutParams(-1,dp(40)));
        } else {
            stage.setLayoutParams(new LinearLayout.LayoutParams(-1,0,1));
            LinearLayout toolbar=row(); toolbar.setPadding(dp(8),0,dp(8),0);
            root.addView(toolbar,0);
            toolbar.addView(title,new LinearLayout.LayoutParams(0,dp(52),1));
            toolbar.addView(gridButton,new LinearLayout.LayoutParams(dp(44),dp(48)));
            toolbar.addView(modeButton,new LinearLayout.LayoutParams(dp(60),dp(44)));
            for(View tool:new View[]{orientationButton,settingsButton,openButton})
                toolbar.addView(tool,new LinearLayout.LayoutParams(dp(44),dp(48)));
            fileLabel.setPadding(dp(16),0,dp(16),0); root.addView(fileLabel,1,new LinearLayout.LayoutParams(-1,dp(28)));
            LinearLayout selector=row(); selector.setPadding(dp(8),dp(4),dp(8),0); root.addView(selector);
            for(View lens:lensButtons) selector.addView(lens,new LinearLayout.LayoutParams(0,dp(40),1));
            LinearLayout transport=row(); transport.setPadding(dp(4),0,dp(4),dp(4)); root.addView(transport);
            transport.addView(playButton,new LinearLayout.LayoutParams(dp(44),dp(48)));
            transport.addView(timeCurrent,new LinearLayout.LayoutParams(dp(44),dp(44)));
            transport.addView(timeline,new LinearLayout.LayoutParams(0,dp(44),1));
            transport.addView(timeTotal,new LinearLayout.LayoutParams(dp(44),dp(44)));
            transport.addView(speedButton,new LinearLayout.LayoutParams(dp(48),dp(44)));
        }
        root.requestApplyInsets();
    }

    private void openLibrary() {
        if(loading || destroyed || (library!=null && library.isShowing())) return;
        boolean wasPlaying=ready && player.isPlaying();
        if(wasPlaying) { player.pause(); updatePlayButton(); }
        library=new RecordingLibrary(this,prefs,new RecordingLibrary.Listener() {
            @Override public void play(Uri uri) { importVideo(uri); }
            @Override public void openFile() { chooseVideo(); }
            @Override public void connect(int kind) {
                Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                String saved=prefs.getString(RecordingStore.KEYS[kind+1],"");
                if(!saved.isEmpty()) intent.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,Uri.parse(saved));
                try { startActivityForResult(intent,21+kind); }
                catch(ActivityNotFoundException error) { showError("无法连接目录","系统未提供目录选择器"); }
            }
        },()->{
            library=null;
            if(ready && !loading && !destroyed && foreground) {
                if(wasPlaying) { cancelMultiFrame(true); startPlayback(); updatePlayButton(); }
                else if(!video.superResActive) scheduleMultiFrame();
            }
        });
        library.show();
    }

    private void chooseVideo() {
        if(loading) return;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent,10);
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request>=20 && request<=22 && result==RESULT_OK && data!=null && data.getData()!=null) {
            Uri uri=data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
                String key=RecordingStore.KEYS[request-20], previous=prefs.getString(key,"");
                prefs.edit().putString(key,uri.toString()).apply();
                boolean reused=false;
                for(String other:RecordingStore.KEYS) if(prefs.getString(other,"").equals(previous)) reused=true;
                if(!previous.isEmpty() && !reused) try { getContentResolver().releasePersistableUriPermission(Uri.parse(previous),Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch(SecurityException ignored) { }
                if(library==null) openLibrary(); else library.refresh();
            } catch(SecurityException error) { showError("目录授权失败","请重新连接录像目录"); }
            return;
        }
        if(request==10 && result==RESULT_OK && data!=null && data.getData()!=null) {
            try { getContentResolver().takePersistableUriPermission(data.getData(),Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch(SecurityException ignored) { }
            importVideo(data.getData());
        }
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent);
        if(intent.getData()!=null) importVideo(intent.getData());
    }
    private void importVideo(Uri uri) {
        if(loading) return;
        cancelMultiFrame(true);
        autoPlayOnPrepare=true;
        releasePlayer(); video.clearVideo();
        loading=true; busy.setVisibility(View.VISIBLE); empty.setVisibility(View.GONE);
        openButton.setEnabled(false); settingsButton.setEnabled(false); speedButton.setEnabled(false); timeline.setEnabled(false);
        status.setText("正在读取视频");
        final int importFps=fps;
        importer.execute(() -> {
            try {
                VideoImporter.Result result=VideoImporter.prepare(this,uri,importFps,message -> {
                    pendingStatus=message;
                });
                handler.post(() -> {
                    if(destroyed) return;
                    currentFile=result.file(); currentName=result.name(); rawVideo=result.raw(); importedFps=importFps; resumePosition=0;
                    prefs.edit().putString("name",currentName).putBoolean("rawVideo",rawVideo).putInt("importedFps",importedFps).putInt("position",0).apply();
                    finishImport(); startPlayer();
                });
            } catch(Exception | OutOfMemoryError error) {
                Log.e("LeapVideo","Import failed",error);
                handler.post(() -> {
                    if(destroyed) return;
                    finishImport(); currentFile=null; empty.setVisibility(View.VISIBLE);
                    showError("无法导入视频",error.getMessage());
                });
            }
        });
    }
    private void finishImport() {
        loading=false; busy.setVisibility(View.GONE); openButton.setEnabled(true); settingsButton.setEnabled(true); speedButton.setEnabled(true);
    }
    @Override public void surfaceReady(Surface surface) {
        outputSurface=surface;
        if(player!=null) { player.setSurface(surface); if(ready) player.seekTo(player.getCurrentPosition()); }
        else startPlayer();
    }
    private void startPlayer() {
        if(outputSurface==null || currentFile==null || loading || destroyed || player!=null) return;
        appliedSpeed=1f;
        MediaPlayer next=new MediaPlayer(); player=next;
        try {
            next.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
            next.setSurface(outputSurface); next.setDataSource(currentFile.getAbsolutePath());
            next.setOnPreparedListener(p -> {
                if(player!=p) return;
                int w=p.getVideoWidth(), h=p.getVideoHeight();
                if(w<=0 || h<=0 || w%2!=0 || h%2!=0) {
                    releasePlayer(); showError("无法播放","视频尺寸不支持四路分割"); return;
                }
                ready=true; video.sourceWidth=w; video.sourceHeight=h;
                video.requestRender(); lensLabels.invalidate(); timeline.setEnabled(true);
                empty.setVisibility(View.GONE); updateFileLabel();
                timeTotal.setText(formatTime(p.getDuration()));
                if(resumePosition>0 && resumePosition<p.getDuration()) { video.notifySeek(); p.seekTo(resumePosition,MediaPlayer.SEEK_CLOSEST); }
                if(foreground && autoPlayOnPrepare) startPlayback();
                else { resumeOnForeground=autoPlayOnPrepare; if(!autoPlayOnPrepare) scheduleMultiFrame(); }
                updatePlayButton();
            });
            next.setOnSeekCompleteListener(p -> {
                if(player==p && ready && !seeking && !p.isPlaying()) scheduleMultiFrame();
            });
            next.setOnCompletionListener(p -> { updatePlayButton(); scheduleMultiFrame(); });
            next.setOnErrorListener((p,what,extra) -> {
                Log.e("LeapVideo","Playback error "+what+"/"+extra);
                releasePlayer(); showError("无法播放视频","解码器错误 "+what+" / "+extra); return true;
            });
            next.prepareAsync();
        } catch(Exception error) { releasePlayer(); showError("无法播放视频",error.getMessage()); }
    }
    private void updateFileLabel() {
        fileLabel.setText(getString(R.string.video_metadata,currentName,video.sourceWidth,video.sourceHeight,
                video.sourceWidth/2,video.sourceHeight/2,rawVideo ? getString(R.string.video_fps,importedFps) : ""));
    }
    private void releasePlayer() {
        cancelMultiFrame(false);
        ready=false; seeking=false; appliedSpeed=1f;
        if(player!=null) { player.release(); player=null; }
        if(playButton!=null) updatePlayButton();
    }
    private void startPlayback() {
        if(!ready || player==null) return;
        float speed=SPEED_VALUES[speedIndex];
        if(!player.isPlaying()) player.start();
        if(Math.abs(appliedSpeed-speed)>.001f || Math.abs(speed-1f)>.001f) applyPlaybackSpeed(player,speed);
    }
    private void applyPlaybackSpeed(MediaPlayer target,float speed) {
        try {
            target.setPlaybackParams(new PlaybackParams().setSpeed(speed));
            appliedSpeed=speed;
        } catch(RuntimeException error) {
            String label=speedLabels[speedIndex];
            Log.w("LeapVideo","Playback speed unsupported: "+label,error);
            speedIndex=2; appliedSpeed=1f; updateSpeedButton(); saveSettings();
            showError("不支持此倍速","当前视频或设备不支持 "+label+" 播放");
        }
    }
    private static int speedIndexFor(float speed) {
        int best=2; float bestDiff=Float.MAX_VALUE;
        for(int i=0;i<SPEED_VALUES.length;i++) {
            float diff=Math.abs(SPEED_VALUES[i]-speed);
            if(diff<bestDiff) { bestDiff=diff; best=i; }
        }
        return bestDiff<.02f ? best : 2;
    }
    private void updateSpeedButton() {
        if(speedButton==null) return;
        speedButton.setText(speedLabels[speedIndex]);
        speedButton.setTextColor(speedIndex==2 ? Color.WHITE : ACCENT);
    }
    private void speedMenu(View anchor) {
        PopupMenu menu=new PopupMenu(this,anchor);
        for(int i=0;i<SPEED_VALUES.length;i++) menu.getMenu().add(0,i,i,speedLabels[i]);
        menu.getMenu().setGroupCheckable(0,true,true);
        menu.getMenu().getItem(speedIndex).setChecked(true);
        menu.setOnMenuItemClickListener(item -> {
            int chosen=item.getItemId();
            if(chosen>=0 && chosen<SPEED_VALUES.length) {
                speedIndex=chosen; updateSpeedButton(); saveSettings();
                if(ready && player!=null && player.isPlaying()) applyPlaybackSpeed(player,SPEED_VALUES[speedIndex]);
            }
            return true;
        });
        menu.show();
    }
    private void togglePlay() {
        if(!ready) return;
        if(player.isPlaying()) {
            player.pause();
            updatePlayButton();
            scheduleMultiFrame();
        } else {
            cancelMultiFrame(true);
            if(player.getCurrentPosition()>=player.getDuration()-80) { video.notifySeek(); player.seekTo(0); }
            startPlayback();
            updatePlayButton();
        }
    }
    private void cancelMultiFrame(boolean clearTex) {
        srGeneration.incrementAndGet();
        handler.removeCallbacks(startMultiFrame);
        srComputing=false;
        if(srFuture!=null) { srFuture.cancel(true); srFuture=null; }
        if(clearTex && video!=null) video.clearSuperRes();
        if(lensLabels!=null) lensLabels.invalidate();
    }
    private void scheduleMultiFrame() {
        cancelMultiFrame(false);
        if(video!=null) { video.paused=ready && foreground && player!=null && !player.isPlaying() && !seeking; video.requestRender(); }
        if(!ready || destroyed || loading || !foreground || player==null || player.isPlaying()
                || (library!=null && library.isShowing())
                || !video.corrected || !video.detailEnabled || !video.multiFrameEnabled || currentFile==null) return;
        handler.postDelayed(startMultiFrame, 120);
    }
    private final Runnable startMultiFrame = () -> {
        if(!ready || destroyed || loading || !foreground || player==null || player.isPlaying()
                || !video.corrected || !video.detailEnabled || !video.multiFrameEnabled || currentFile==null) return;
        final int gen = srGeneration.incrementAndGet();
        final File file = currentFile;
        final long targetUs = Math.max(0L, player.getCurrentPosition()) * 1000L;
        final int maxTex = video.maxTextureSize;
        srComputing = true;
        lensLabels.invalidate();
        srFuture = srExecutor.submit(() -> {
            try {
                MultiFrameEnhancer.Result res = multiFrame.enhance(file, targetUs, maxTex,
                        () -> gen != srGeneration.get() || Thread.currentThread().isInterrupted());
                if(res != null && gen == srGeneration.get() && !destroyed) {
                    video.applySuperRes(gen, srGeneration::get, res.rgba(), res.width(), res.height(), () -> {
                        if(gen == srGeneration.get()) { srComputing = false; lensLabels.invalidate(); }
                    });
                } else if(gen == srGeneration.get()) {
                    handler.post(() -> { srComputing = false; lensLabels.invalidate(); });
                }
            } catch(Exception | OutOfMemoryError error) {
                Log.w("LeapVideo", "Multi-frame SR skipped", error);
                handler.post(() -> { if(gen == srGeneration.get()) { srComputing = false; lensLabels.invalidate(); } });
            }
        });
    };
    private void updatePlayButton() {
        boolean playing=ready && player!=null && player.isPlaying();
        if(video!=null) { video.paused=ready && foreground && !playing && !seeking; video.requestRender(); }
        playButton.setImageResource(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play);
        playButton.setContentDescription(playing ? "暂停" : "播放");
        playButton.setTooltipText(playing ? "暂停" : "播放"); playButton.setEnabled(ready);
    }
    @Override public void selected(int lens) {
        video.selected=Math.max(-1,Math.min(3,lens)); video.requestRender();
        for(int i=0;i<4;i++) {
            boolean active=video.selected==i;
            lensButtons[i].setTextColor(active ? ACCENT : 0xFFCED4D8);
            lensButtons[i].setBackgroundColor(active ? 0xFF243A34 : Color.TRANSPARENT);
            lensButtons[i].setSelected(active);
        }
        gridButton.setColorFilter(video.selected<0 ? ACCENT : Color.WHITE);
        lensLabels.invalidate(); saveSettings();
    }

    @Override public void adjusted() { lensLabels.invalidate(); }
    @Override public void renderError(String message) { showError("GPU 校正初始化失败",message); }
    private void saveSettings() {
        if(video==null || prefs==null) return;
        SharedPreferences.Editor editor=prefs.edit().putInt("selected",video.selected).putBoolean("corrected",video.corrected)
                .putBoolean("detailEnabled",video.detailEnabled).putBoolean("clarityEnabled",video.clarityEnabled)
                .putBoolean("multiFrameEnabled",video.multiFrameEnabled)
                .putBoolean("aiEnabled",video.aiEnabled)
                .putBoolean("preserveDetail",video.preserveDetail)
                .putFloat("playbackSpeed",SPEED_VALUES[speedIndex])
                .putFloat("detailStrength",video.detailStrength).putInt("projectionMode",video.projectionMode)
                .remove("fillScreen").putBoolean("viewDefaultsV2",true).putBoolean("clarityV2",true);
        for(int i=0;i<4;i++) video.lenses[i].save(editor,i);
        editor.apply();
    }
    private void orientationMenu(View anchor) {
        PopupMenu menu=new PopupMenu(this,anchor);
        menu.getMenu().add(0,0,0,"自动旋转"); menu.getMenu().add(0,1,1,"横屏"); menu.getMenu().add(0,2,2,"竖屏");
        menu.setOnMenuItemClickListener(item -> {
            setRequestedOrientation(item.getItemId()==1 ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE :
                    item.getItemId()==2 ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
            return true;
        }); menu.show();
    }

    private void settings() {
        LinearLayout body=new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(20),dp(8),dp(20),0);
        Switch preserve=new Switch(this); preserve.setText("原始细节优先"); preserve.setTextSize(14);
        preserve.setContentDescription("原始细节优先"); preserve.setChecked(video.preserveDetail);
        body.addView(preserve,new LinearLayout.LayoutParams(-1,dp(48)));
        body.addView(text(getString(R.string.preserve_detail_note),12,0xFFABB5BD));
        Switch detail=new Switch(this); detail.setText("高清画面采样"); detail.setTextSize(14); detail.setChecked(video.detailEnabled);
        detail.setContentDescription("高清画面采样"); body.addView(detail,new LinearLayout.LayoutParams(-1,dp(48)));
        SeekBar strength=slider(body,"细节增强",0,100,video.detailStrength*100,1,v -> video.detailStrength=v/100,"%");
        strength.setEnabled(video.detailEnabled);
        Switch clarity=new Switch(this); clarity.setText("通透去灰增强"); clarity.setTextSize(14); clarity.setChecked(video.clarityEnabled);
        clarity.setContentDescription("通透去灰增强"); clarity.setEnabled(video.detailEnabled);
        body.addView(clarity,new LinearLayout.LayoutParams(-1,dp(48)));
        clarity.setOnCheckedChangeListener((button,checked) -> {
            video.clarityEnabled=checked; video.requestRender(); saveSettings();
        });
        Switch mfsr=new Switch(this); mfsr.setText(R.string.paused_ai); mfsr.setTextSize(14); mfsr.setChecked(video.aiEnabled);
        mfsr.setContentDescription("暂停 AI 画质增强"); mfsr.setEnabled(video.detailEnabled && !video.preserveDetail);
        body.addView(mfsr,new LinearLayout.LayoutParams(-1,dp(48)));
        mfsr.setOnCheckedChangeListener((button,checked) -> {
            video.aiEnabled=checked;
            scheduleMultiFrame();
            video.requestRender(); lensLabels.invalidate(); saveSettings();
        });
        body.addView(text("暂停后处理当前取景；AI 可能重绘纹理和文字。",12,0xFFABB5BD));
        preserve.setOnCheckedChangeListener((button,checked) -> {
            video.preserveDetail=checked;
            mfsr.setEnabled(video.detailEnabled && !checked);
            cancelMultiFrame(true);
            video.requestRender(); lensLabels.invalidate(); saveSettings();
        });
        detail.setOnCheckedChangeListener((button,checked) -> {
            video.detailEnabled=checked; strength.setEnabled(checked);
            clarity.setEnabled(checked); mfsr.setEnabled(checked && !video.preserveDetail);
            if(checked && !video.superResActive) scheduleMultiFrame();
            video.requestRender(); lensLabels.invalidate(); saveSettings();
        });
        LinearLayout projRow=row(); projRow.addView(text("广角构图",14,Color.WHITE),new LinearLayout.LayoutParams(0,dp(44),1));
        Spinner proj=new Spinner(this); proj.setContentDescription("广角构图");
        proj.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,
                new String[]{"均衡保形（推荐）","自然超广角","标准平面透视"}));
        proj.setSelection(video.projectionMode);
        proj.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) { }
            @Override public void onItemSelected(AdapterView<?> parent,View v,int pos,long id) {
                if(video.projectionMode!=pos) { video.projectionMode=pos; video.requestRender(); saveSettings(); }
            }
        });
        projRow.addView(proj); body.addView(projRow);
        LinearLayout frameRow=row(); frameRow.addView(text("裸 H.264 帧率",14,Color.WHITE),new LinearLayout.LayoutParams(0,dp(44),1));
        Spinner frameRate=new Spinner(this);
        String[] rates={"25 fps","30 fps","20 fps","24 fps","50 fps","60 fps"}; int[] rateValues={25,30,20,24,50,60};
        frameRate.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,rates));
        for(int i=0;i<rateValues.length;i++) if(rateValues[i]==fps) frameRate.setSelection(i);
        frameRate.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) { }
            @Override public void onItemSelected(AdapterView<?> parent,View v,int pos,long id) { fps=rateValues[pos]; prefs.edit().putInt("fps",fps).apply(); }
        });
        frameRow.addView(frameRate); body.addView(frameRow);
        TextView rateNote=text("下次导入裸码流时生效",12,0xFFABB5BD); body.addView(rateNote);
        Spinner choose=new Spinner(this); choose.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,LENS_NAMES));
        choose.setSelection(video.selected<0 ? 0 : video.selected); body.addView(choose,new LinearLayout.LayoutParams(-1,dp(48)));
        LinearLayout params=new LinearLayout(this); params.setOrientation(LinearLayout.VERTICAL); body.addView(params);
        choose.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) { }
            @Override public void onItemSelected(AdapterView<?> parent,View v,int pos,long id) { buildParameters(params,pos); }
        });
        ScrollView scroll=new ScrollView(this); scroll.addView(body);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("校正参数").setView(scroll)
                .setPositiveButton("完成",(d,w) -> saveSettings())
                .setNeutralButton("重置此镜头",null).create();
        dialog.setOnDismissListener(d -> { saveSettings(); updateFileLabelIfReady(); });
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                int i=choose.getSelectedItemPosition(); video.lenses[i].reset(); buildParameters(params,i); video.requestRender();
            });
            dialog.getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels-dp(24),dp(620)),
                    (int)(getResources().getDisplayMetrics().heightPixels*.87f));
        }); dialog.show();
    }
    private void updateFileLabelIfReady() { if(ready) updateFileLabel(); }
    private interface Setter { void set(float v); }
    private void buildParameters(LinearLayout panel,int index) {
        panel.removeAllViews(); Lens lens=video.lenses[index];
        LinearLayout presets=row();
        Button resetView=new Button(this); resetView.setText("还原取景"); resetView.setContentDescription("还原取景");
        resetView.setOnClickListener(v -> {
            lens.viewFov=Lens.DEFAULT_VIEW_FOV; lens.yaw=0; lens.pitch=0;
            video.requestRender(); buildParameters(panel,index); saveSettings();
        });
        presets.addView(resetView,new LinearLayout.LayoutParams(-2,dp(48)));
        Button driveView=new Button(this); driveView.setText("四路行车平视"); driveView.setContentDescription("四路行车平视");
        driveView.setOnClickListener(v -> {
            for(int i=0;i<4;i++) video.lenses[i].applyDrivingPreset(i);
            video.requestRender(); buildParameters(panel,index); saveSettings();
        });
        LinearLayout.LayoutParams driveLp=new LinearLayout.LayoutParams(-2,dp(48));
        driveLp.leftMargin=dp(8); presets.addView(driveView,driveLp);
        panel.addView(presets);
        Spinner model=new Spinner(this); model.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,
                new String[]{"等距鱼眼", "等立体角鱼眼"})); model.setSelection(lens.model); panel.addView(model);
        model.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> p) { }
            @Override public void onItemSelected(AdapterView<?> p,View v,int pos,long id) { lens.model=pos; video.requestRender(); }
        });
        slider(panel,"镜头视场角",160,240,lens.lensFov,1,v -> lens.lensFov=v,"°");
        slider(panel,"显示视场角",35,140,lens.viewFov,1,v -> lens.viewFov=v,"°");
        slider(panel,"水平视角",-80,80,lens.yaw,1,v -> lens.yaw=v,"°");
        slider(panel,"垂直视角",-70,70,lens.pitch,1,v -> lens.pitch=v,"°");
        slider(panel,"画面旋转",-180,180,lens.roll,1,v -> lens.roll=v,"°");
        slider(panel,"光心 X",35,65,lens.centerX*100,.1f,v -> lens.centerX=v/100,"%");
        slider(panel,"光心 Y",30,70,lens.centerY*100,.1f,v -> lens.centerY=v/100,"%");
        slider(panel,"成像半径 / 单目宽度",35,75,lens.radius*100,.1f,v -> lens.radius=v/100,"%");
    }
    private SeekBar slider(LinearLayout panel,String name,float min,float max,float value,float step,Setter setter,String unit) {
        TextView label=text(getString(R.string.lens_parameter,name,value,unit),13,0xFFD6DDE2);
        label.setPadding(0,dp(8),0,0); panel.addView(label);
        SeekBar seek=new SeekBar(this); seek.setMax(Math.round((max-min)/step)); seek.setProgress(Math.round((value-min)/step));
        seek.setContentDescription(name); panel.addView(seek,new LinearLayout.LayoutParams(-1,dp(40)));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
            @Override public void onProgressChanged(SeekBar s,int p,boolean user) {
                float next=min+p*step; setter.set(next);
                label.setText(getString(R.string.lens_parameter,name,next,unit)); video.requestRender();
            }
        });
        return seek;
    }

    @Override public void onBackPressed() {
        if(video.selected>=0) selected(-1); else super.onBackPressed();
    }
    @Override protected void onResume() {
        super.onResume(); foreground=true; video.onResume();
        if(ready && resumeOnForeground) { cancelMultiFrame(true); startPlayback(); resumeOnForeground=false; updatePlayButton(); }
        else if(ready && !player.isPlaying()) scheduleMultiFrame();
    }
    @Override protected void onPause() {
        foreground=false;
        video.paused=false;
        cancelMultiFrame(false);
        if(ready) {
            resumeOnForeground=player.isPlaying();
            if(resumeOnForeground) player.pause();
            resumePosition=player.getCurrentPosition();
            prefs.edit().putInt("position",resumePosition).apply();
        }
        saveSettings(); video.onPause(); super.onPause();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("playWhenReady",foreground && ready ? player.isPlaying() : resumeOnForeground);
        super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy() {
        destroyed=true; cancelMultiFrame(false); if(library!=null) library.dismiss();
        handler.removeCallbacksAndMessages(null); releasePlayer();
        importer.shutdownNow(); srExecutor.shutdownNow(); multiFrame.shutdown();
        super.onDestroy();
    }
    private final Runnable tick=new Runnable() {
        @Override public void run() {
            if(destroyed) return;
            if(loading) status.setText(pendingStatus.isEmpty() ? "正在读取视频" : pendingStatus);
            if(ready && !seeking) {
                int pos=player.getCurrentPosition(), duration=player.getDuration();
                String current=formatTime(pos);
                if(!current.contentEquals(timeCurrent.getText())) timeCurrent.setText(current);
                int progress=duration>0 ? (int)(1000L*pos/duration) : 0;
                if(timeline.getProgress()!=progress) timeline.setProgress(progress);
            }
            handler.postDelayed(this,200);
        }
    };
    private void showError(String title,String message) {
        if(!destroyed) new AlertDialog.Builder(this).setTitle(title).setMessage(message==null ? "未知错误" : message).setPositiveButton("关闭",null).show();
    }
    private LinearLayout row() { LinearLayout layout=new LinearLayout(this); layout.setGravity(Gravity.CENTER_VERTICAL); return layout; }
    private TextView text(String value,int size,int color) {
        TextView view=new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(color); view.setGravity(Gravity.CENTER_VERTICAL); return view;
    }
    private ImageButton icon(int resource,String label,View.OnClickListener listener) {
        ImageButton button=new ImageButton(this); button.setImageResource(resource); button.setColorFilter(Color.WHITE);
        button.setContentDescription(label); button.setTooltipText(label);
        android.util.TypedValue background=new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,background,true);
        button.setBackgroundResource(background.resourceId);
        button.setPadding(dp(10),dp(10),dp(10),dp(10)); button.setOnClickListener(listener);
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(44),dp(48))); return button;
    }
    private int dp(float value) { return Math.round(value*getResources().getDisplayMetrics().density); }
    private static String formatTime(long millis) {
        long seconds=millis/1000;
        return seconds>=3600 ? String.format(Locale.ROOT,"%d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60) : String.format(Locale.ROOT,"%02d:%02d",seconds/60,seconds%60);
    }
    private final class LensLabels extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        LensLabels() { super(MainActivity.this); setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); }
        @Override protected void onDraw(Canvas canvas) {
            if(!ready) return;
            paint.setTextSize(dp(11));
            boolean showSr = !video.preserveDetail && video.corrected && video.detailEnabled && video.aiEnabled && video.paused
                    && !video.aiStatus.isEmpty();
            for(int i=0;i<4;i++) {
                if(video.selected>=0 && video.selected!=i) continue;
                RectF rect=video.viewport(i); String label=LENS_NAMES[i];
                float x=rect.left+dp(8), y=rect.top+dp(8), w=paint.measureText(label)+dp(14);
                paint.setColor(0xBF14171A);
                canvas.drawRoundRect(x,y,x+w,y+dp(23),dp(3),dp(3),paint);
                paint.setColor(Color.WHITE); canvas.drawText(label,x+dp(7),y+dp(16),paint);
                if(showSr && (video.selected==i || (video.selected<0 && i==0))) {
                    String badge = video.aiStatus;
                    float bx = x + w + dp(6), bw = paint.measureText(badge) + dp(14);
                    paint.setColor(0xCC14171A);
                    canvas.drawRoundRect(bx,y,bx+bw,y+dp(23),dp(3),dp(3),paint);
                    paint.setColor("AI 增强".equals(video.aiStatus) ? ACCENT : 0xFFABB5BD);
                    canvas.drawText(badge,bx+dp(7),y+dp(16),paint);
                }
            }
        }
    }
}
