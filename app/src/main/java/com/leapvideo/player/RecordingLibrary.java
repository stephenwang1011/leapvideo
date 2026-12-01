package com.leapvideo.player;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

final class RecordingLibrary {
    interface Listener { void play(Uri uri); void connect(int kind); void openFile(); }
    private final Activity activity;
    private final SharedPreferences prefs;
    private final Listener listener;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Dialog dialog;
    private final RadioButton[] tabs=new RadioButton[2];
    private final Spinner dates;
    private final TextView status;
    private final ImageButton refresh;
    private final ProgressBar progress;
    private final ListView list;
    private List<Recording> clips=Collections.emptyList();
    private List<String> dateValues=Collections.singletonList("全部日期");
    private int kind, generation;
    private boolean receiverRegistered, updatingDates;
    private Future<?> job;
    private final BroadcastReceiver storageReceiver=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) { refresh(); }
    };

    RecordingLibrary(Activity activity,SharedPreferences prefs,Listener listener,Runnable onDismiss) {
        this.activity=activity; this.prefs=prefs; this.listener=listener;
        kind=Math.max(0,Math.min(1,prefs.getInt("library.kind",0)));
        dialog=new Dialog(activity,R.style.AppTheme);
        LinearLayout body=new LinearLayout(activity); body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(0xFF14171A); body.setFitsSystemWindows(true);
        LinearLayout toolbar=row(); toolbar.setPadding(dp(8),0,dp(8),0);
        toolbar.addView(icon(android.R.drawable.ic_media_previous,"关闭录像库",v->dialog.dismiss()));
        TextView title=text("录像库",18,Color.WHITE); toolbar.addView(title,new LinearLayout.LayoutParams(0,dp(52),1));
        refresh=icon(android.R.drawable.ic_popup_sync,"刷新录像",v->refresh()); toolbar.addView(refresh);
        toolbar.addView(icon(android.R.drawable.ic_menu_add,"连接录像目录",this::sourceMenu));
        body.addView(toolbar);
        RadioGroup categories=new RadioGroup(activity); categories.setOrientation(LinearLayout.HORIZONTAL);
        for(int i=0;i<2;i++) {
            final int index=i;
            RadioButton tab=new RadioButton(activity); tab.setId(View.generateViewId()); tab.setText(Recording.LABELS[i]);
            tab.setTextColor(Color.WHITE); tab.setContentDescription(Recording.LABELS[i]); tab.setTextSize(14);
            categories.addView(tab,new LinearLayout.LayoutParams(0,dp(48),1)); tabs[i]=tab;
            tab.setOnClickListener(v->{ kind=index; prefs.edit().putInt("library.kind",kind).apply(); updateDates(null); });
        }
        tabs[kind].setChecked(true); body.addView(categories);
        dates=new Spinner(activity); dates.setContentDescription("录像日期"); body.addView(dates,new LinearLayout.LayoutParams(-1,dp(48)));
        dates.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) { }
            @Override public void onItemSelected(AdapterView<?> parent,View view,int position,long id) { if(!updatingDates) render(); }
        });
        progress=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal); progress.setIndeterminate(true);
        body.addView(progress,new LinearLayout.LayoutParams(-1,dp(3)));
        status=text("正在扫描录像",13,0xFFABB5BD); status.setPadding(dp(16),0,dp(16),0);
        body.addView(status,new LinearLayout.LayoutParams(-1,dp(36)));
        FrameLayout area=new FrameLayout(activity); body.addView(area,new LinearLayout.LayoutParams(-1,0,1));
        list=new ListView(activity); list.setDividerHeight(dp(1)); list.setContentDescription("录像列表"); area.addView(list);
        TextView empty=text("暂无录像",15,0xFFABB5BD); empty.setGravity(Gravity.CENTER); area.addView(empty,new FrameLayout.LayoutParams(-1,-1)); list.setEmptyView(empty);
        list.setOnItemClickListener((parent,view,position,id)->{
            Object item=parent.getItemAtPosition(position);
            if(item instanceof Recording clip) { listener.play(Uri.parse(clip.uri)); dialog.dismiss(); }
        });
        dialog.setContentView(body);
        dialog.setOnDismissListener(d->{
            generation++; if(job!=null) job.cancel(true); worker.shutdownNow();
            if(receiverRegistered) activity.unregisterReceiver(storageReceiver);
            onDismiss.run();
        });
        updateDates(null);
    }

    void show() {
        dialog.show(); dialog.getWindow().setLayout(-1,-1);
        IntentFilter filter=new IntentFilter(); filter.addDataScheme("file");
        for(String action:new String[]{Intent.ACTION_MEDIA_MOUNTED,Intent.ACTION_MEDIA_UNMOUNTED,Intent.ACTION_MEDIA_EJECT,Intent.ACTION_MEDIA_REMOVED}) filter.addAction(action);
        if(Build.VERSION.SDK_INT>=33) activity.registerReceiver(storageReceiver,filter,Context.RECEIVER_NOT_EXPORTED);
        else activity.registerReceiver(storageReceiver,filter);
        receiverRegistered=true; refresh();
    }
    void dismiss() { dialog.dismiss(); }
    boolean isShowing() { return dialog.isShowing(); }
    void refresh() {
        if(!dialog.isShowing()) return;
        int revision=++generation; if(job!=null) job.cancel(true);
        progress.setVisibility(View.VISIBLE); refresh.setEnabled(false); status.setText("正在扫描录像");
        String selected=dates.getSelectedItem()==null ? null : dates.getSelectedItem().toString();
        job=worker.submit(()->{
            try {
                RecordingStore.Result result=new RecordingStore(activity.getApplicationContext(),prefs).scan();
                handler.post(()->{
                    if(generation!=revision || !dialog.isShowing()) return;
                    clips=result.clips(); progress.setVisibility(View.GONE); refresh.setEnabled(true);
                    int[] counts=new int[2]; for(Recording clip:clips) counts[clip.kind]++;
                    for(int i=0;i<2;i++) tabs[i].setText(activity.getString(R.string.library_count,Recording.LABELS[i],counts[i]));
                    status.setText(result.errors()>0 ? "部分目录不可用 · "+clips.size()+" 段录像" :
                            result.limited() ? "目录过大 · 已显示 "+clips.size()+" 段录像" :
                            result.sources()==0 ? "未连接录像目录" : clips.size()+" 段录像");
                    updateDates(selected);
                });
            } catch(Exception error) {
                handler.post(()->{ if(generation==revision && dialog.isShowing()) {
                    clips=Collections.emptyList(); updateDates(null);
                    progress.setVisibility(View.GONE); refresh.setEnabled(true); status.setText("目录不可用，请重新连接");
                }});
            }
        });
    }
    private void updateDates(String selected) {
        TreeSet<String> values=new TreeSet<>(Comparator.reverseOrder()); boolean unknown=false;
        for(Recording clip:clips) if(clip.kind==kind) {
            if("日期未知".equals(clip.date)) unknown=true; else values.add(clip.date);
        }
        dateValues=new ArrayList<>(); dateValues.add("全部日期"); dateValues.addAll(values); if(unknown) dateValues.add("日期未知");
        updatingDates=true;
        dates.setAdapter(new ArrayAdapter<>(activity,android.R.layout.simple_spinner_dropdown_item,dateValues));
        dates.setSelection(selected==null ? 0 : Math.max(0,dateValues.indexOf(selected))); updatingDates=false; render();
    }
    private void render() {
        int selected=dates.getSelectedItemPosition(); String date=selected>0 && selected<dateValues.size() ? dateValues.get(selected) : null;
        List<Object> rows=new ArrayList<>(); String prior="";
        for(Recording clip:clips) if(clip.kind==kind && (date==null || date.equals(clip.date))) {
            if(!clip.date.equals(prior)) { rows.add(clip.date); prior=clip.date; }
            rows.add(clip);
        }
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return rows.size(); }
            @Override public Object getItem(int p) { return rows.get(p); }
            @Override public long getItemId(int p) { return p; }
            @Override public boolean isEnabled(int p) { return rows.get(p) instanceof Recording; }
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public View getView(int p,View recycled,ViewGroup parent) {
                Object item=rows.get(p);
                if(item instanceof String date) {
                    TextView label=text(date,13,0xFF52D7AF); label.setPadding(dp(16),dp(12),dp(16),dp(8)); return label;
                }
                Recording clip=(Recording)item;
                LinearLayout row=new LinearLayout(activity); row.setOrientation(LinearLayout.VERTICAL); row.setPadding(dp(16),dp(10),dp(16),dp(10));
                TextView name=text(clip.name,15,Color.WHITE); name.setSingleLine(true); name.setEllipsize(TextUtils.TruncateAt.MIDDLE); row.addView(name);
                TextView meta=text(clip.time+"  ·  "+android.text.format.Formatter.formatShortFileSize(activity,clip.size),12,0xFFABB5BD); row.addView(meta);
                row.setContentDescription("播放录像 "+clip.name); return row;
            }
        });
    }
    private void sourceMenu(View anchor) {
        PopupMenu menu=new PopupMenu(activity,anchor);
        menu.getMenu().add(0,0,0,"连接录像 U 盘");
        menu.getMenu().add(0,1,1,"连接行车录像目录"); menu.getMenu().add(0,2,2,"连接哨兵录像目录");
        menu.getMenu().add(0,3,3,"打开单个视频"); menu.getMenu().add(0,4,4,"断开已连接目录");
        menu.setOnMenuItemClickListener(item->{
            int id=item.getItemId();
            if(id<=2) listener.connect(id-1);
            else if(id==3) { dialog.dismiss(); listener.openFile(); }
            else {
                Set<String> uris=new HashSet<>(); SharedPreferences.Editor editor=prefs.edit();
                for(String key:RecordingStore.KEYS) { String value=prefs.getString(key,""); if(!value.isEmpty()) uris.add(value); editor.remove(key); }
                editor.apply();
                for(String value:uris) try { activity.getContentResolver().releasePersistableUriPermission(Uri.parse(value),Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch(SecurityException ignored) { }
                refresh();
            }
            return true;
        }); menu.show();
    }
    private ImageButton icon(int image,String label,View.OnClickListener click) {
        ImageButton button=new ImageButton(activity); button.setImageResource(image); button.setColorFilter(Color.WHITE);
        button.setBackgroundColor(Color.TRANSPARENT); button.setContentDescription(label); button.setTooltipText(label); button.setOnClickListener(click);
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(48),dp(48))); return button;
    }
    private TextView text(String value,int sp,int color) { TextView label=new TextView(activity); label.setText(value); label.setTextSize(sp); label.setTextColor(color); label.setGravity(Gravity.CENTER_VERTICAL); return label; }
    private LinearLayout row() { LinearLayout row=new LinearLayout(activity); row.setGravity(Gravity.CENTER_VERTICAL); return row; }
    private int dp(float value) { return Math.round(value*activity.getResources().getDisplayMetrics().density); }
}
