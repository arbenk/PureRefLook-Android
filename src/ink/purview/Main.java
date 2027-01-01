package ink.purview;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.util.ArrayList;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.util.concurrent.*;

public class Main extends Activity {
    final ExecutorService io=Executors.newSingleThreadExecutor();
    private final int ink=0xff192137,muted=0xff69748b,blue=0xff5664df;
    Offline offline;
    final Downloads downloads=new Downloads(this);
    private boolean openingCache;
    private Board board;
    private ImageView header,boardAction,viewPlus,viewMinus,zoomSelection,undoButton,redoButton,deleteButton;
    private LinearLayout footer,viewTools,historyTools;
    FrameLayout root;
    private RsyncBrowser browser;
    volatile int serial;
    private Uri active;
    private JSONObject activeCache;
    Future<?> loading;
    SharedPreferences prefs;
    FileDrawer drawer;
    LocalBrowser localBrowser;
    boolean atHome,tracking,dragging;
    boolean editing, editBusy;
    private ImageView editNoteButton;
    float downX,downY;
    int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}
    GradientDrawable bg(int color,int round){
        GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(round));return g;
    }
    TextView text(String str,int sp,int color,boolean bold){
        TextView v=new TextView(this);v.setText(str);v.setTextSize(sp);v.setTextColor(color);
        v.setGravity(Gravity.CENTER_VERTICAL);if(bold)v.setTypeface(Typeface.DEFAULT_BOLD);return v;
    }
    TextView action(String str,int color,View.OnClickListener on){
        TextView b=text(str,15,Color.WHITE,true);b.setGravity(Gravity.CENTER);b.setBackground(bg(color,14));
        b.setPadding(dp(18),0,dp(18),0);b.setMinHeight(dp(48));b.setOnClickListener(on);return b;
    }
    LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    void gap(LinearLayout box,int px){box.addView(new Space(this),1,dp(px));}
    protected void onCreate(Bundle saved){
        super.onCreate(saved);
        offline=Offline.instance(this);
        prefs=getSharedPreferences("library",MODE_PRIVATE);
        root=new FrameLayout(this);
        root.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            return i.consumeSystemWindowInsets();
        });
        setContentView(root);
        Uri uri=saved!=null?saved.getParcelable("uri"):getIntent().getData();
        if(uri!=null)open(uri);else {home();promptConflict();}
        for(JSONObject entry:offline.entries())if(entry.optBoolean("queued")){UploadJob.schedule(this);break;}
    }
    protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);state.putParcelable("uri",active);
    }
    void picker(){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if(localBrowser!=null&&localBrowser.tree!=null&&!localBrowser.trail.isEmpty()){
            ArrayList<String> path=localBrowser.trail;
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI,DocumentsContract.buildDocumentUriUsingTree(localBrowser.tree,path.get(path.size()-1)));
        }
        try{startActivityForResult(intent,10);}catch(ActivityNotFoundException ex){alert("未找到系统文件选择器");}
    }
    protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(req==12&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            addImage(data.getData());
            return;
        }
        if(req==13&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            savePur(data.getData());
            return;
        }
        if(req==11&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            if(drawer==null)openDrawer(false);
            if(localBrowser!=null)localBrowser.start(data.getData());
            return;
        }
        if(req==10&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            Uri uri=data.getData();
            try{getContentResolver().takePersistableUriPermission(uri,data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION));}catch(SecurityException ignored){}
            open(uri);
        }
    }
    boolean resumeLocation(){return prefs.getBoolean("resumeLocation",true);}
    void cancelSource(){
        serial++;localBrowser=null;disconnect();
        if(loading!=null){loading.cancel(true);loading=null;}
    }
    void selectSource(boolean remote){
        cancelSource();drawer.select(remote);
        if(!remote&&resumeLocation())prefs.edit().putBoolean("remote",false).apply();
        if(remote)rsync();
        else{localBrowser=new LocalBrowser(this);localBrowser.start(null);}
    }
    void attachDrawer(){
        drawer=new FileDrawer(this);root.addView(drawer,-1,-1);
        drawer.select(lastRemote());drawer.move(-drawer.width);
    }
    void openDrawer(boolean remote){
        if(atHome&&browser!=null)return;
        attachDrawer();drawer.reveal();selectSource(remote);
    }
    boolean lastRemote(){return resumeLocation()&&prefs.getBoolean("remote",false);}
    public boolean dispatchTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            downX=e.getX();downY=e.getY();dragging=false;
            tracking=atHome&&drawer!=null&&downX<drawer.width;
        }
        if(tracking){
            float dx=e.getX()-downX,dy=Math.abs(e.getY()-downY);
            if(action==MotionEvent.ACTION_MOVE&&!dragging){
                if((dy>dp(12)&&dy>Math.abs(dx))||e.getPointerCount()>1||dx>dp(12))tracking=false;
                else if(-dx>dp(16)&&Math.abs(dx)>dy*1.6f){
                    MotionEvent cancel=MotionEvent.obtain(e);cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);cancel.recycle();
                    dragging=true;
                }
            }
            if(dragging&&drawer!=null){
                drawer.move(dx);
                if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                    boolean success=action==MotionEvent.ACTION_UP&&-dx>Math.min(dp(72),drawer.width*.25f);
                    if(success)drawer.close();else drawer.reveal();
                    tracking=dragging=false;
                }
                return true;
            }
        }
        return super.dispatchTouchEvent(e);
    }
    void settings(){
        if(browser!=null)return;
        LinearLayout box=new LinearLayout(new ContextThemeWrapper(this,android.R.style.Theme_Material_Light));
        box.setOrientation(LinearLayout.VERTICAL);
        int pad=dp(20);box.setPadding(pad,pad,pad,pad);
        ScrollView options=new ScrollView(this);options.addView(box);
        AlertDialog dialog=new AlertDialog.Builder(this,android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("设置").setView(options).setPositiveButton("完成",null).create();
        box.addView(action("rsync 连接源",blue,v->{dialog.dismiss();serverSettings();}),-1,dp(48));
        gap(box,12);
        Switch resume=setting(box,"记住上次位置","resumeLocation",true);
        resume.setOnCheckedChangeListener((v,enabled)->{
            String old=prefs.getString("tree",null);
            prefs.edit().putBoolean("resumeLocation",enabled).remove("tree").remove("trail").remove("remote").apply();
            SharedPreferences dirs=getSharedPreferences("locations",MODE_PRIVATE);
            dirs.edit().clear().apply();
            if(old!=null)releaseUnused(Uri.parse(old),history());
        });
        setting(box,"本地只显示 .pur 文件","onlyPur",false);
        box.addView(text("关闭位置记忆会清除目录位置，已缓存的画布会保留。",13,muted,false));
        setting(box,"下拉刷新时上传修改","pullUpload",false);
        CheckBox auto=new CheckBox(box.getContext());
        auto.setText("下拉同步时自动下载最新版");auto.setTextColor(ink);
        auto.setChecked(prefs.getBoolean("autoDownload",false));
        auto.setOnCheckedChangeListener((v,on)->prefs.edit().putBoolean("autoDownload",on).apply());
        box.addView(auto,-1,dp(54));
        dialog.show();
    }
    Switch setting(LinearLayout box,String label,String key,boolean def){
        Switch toggle=new Switch(box.getContext());toggle.setText(label);toggle.setTextSize(15);toggle.setTextColor(ink);
        toggle.setChecked(prefs.getBoolean(key,def));toggle.setMinHeight(dp(54));
        toggle.setOnCheckedChangeListener((v,enabled)->prefs.edit().putBoolean(key,enabled).apply());
        box.addView(toggle,-1,-2);return toggle;
    }
    void alert(String message){
        new AlertDialog.Builder(this).setTitle("无法打开地图").setMessage(message).setPositiveButton("知道了",null).show();
    }
    void reset(){
        atHome=false;drawer=null;localBrowser=null;tracking=false;editing=false;editBusy=false;activeCache=null;
        serial++;active=null;openingCache=false;
        if(loading!=null){loading.cancel(true);loading=null;}
        if(board!=null){board.dispose();board=null;}
        root.removeAllViews();
    }
    JSONArray history(){
        try{return new JSONArray(prefs.getString("recent","[]"));}catch(Exception ex){return new JSONArray();}
    }
    boolean showingBoard(){return board!=null;}
    void disconnect(){if(browser!=null){browser.close();browser=null;}}
    void rsync(){startRsync(true);}
    void serverSettings(){startRsync(false);}
    void startRsync(boolean browse){disconnect();browser=new RsyncBrowser(this);browser.configure(browse);}
    void sourceRow(LinearLayout box,String label,int color,View.OnClickListener open,String extra,View.OnClickListener more){
        LinearLayout row=new LinearLayout(this);
        TextView primary=action(label,color,open);
        primary.setPadding(dp(6),0,dp(6),0);
        row.addView(primary,new LinearLayout.LayoutParams(0,dp(50),1));
        row.addView(new Space(this),dp(8),1);
        TextView secondary=action(extra,0xffe3e8f5,more);
        secondary.setPadding(dp(6),0,dp(6),0);secondary.setTextColor(ink);
        row.addView(secondary,dp(92),dp(50));box.addView(row);
    }
    void home(){disconnect();library();}
    private ScrollView libraryScroll;
    private boolean deferredRefresh;
    void download(String account,String path,long size){
        downloads.add(account,path,size);
        home();
    }
    void downloadFinished(){
        if(!atHome||isDestroyed())return;
        if(browser!=null||drawer!=null){deferredRefresh=true;return;}
        finishSync(null);
    }
    void drawerClosed(){
        if(deferredRefresh)downloadFinished();
    }
    void finishSync(String error){
        int y=libraryScroll.getScrollY();
        home();
        ScrollView target=libraryScroll;
        target.post(()->target.scrollTo(0,y));
        if(error!=null)new AlertDialog.Builder(this).setTitle("同步失败").setMessage(error)
            .setPositiveButton("知道了",null).show();
    }
    private final java.util.Map<String,java.util.function.IntConsumer> uploadViews=new java.util.HashMap<>();
    private final Offline.Progress uploadProgress=(key,percent)->runOnUiThread(()->{
        java.util.function.IntConsumer render=uploadViews.get(key);
        if(render!=null)render.accept(percent);
    });
    private final ArrayList<Runnable> checkIndicators=new ArrayList<>();
    void library(){
        uploadViews.clear();checkIndicators.clear();
        deferredRefresh=false;
        reset();atHome=true;
        root.setBackgroundColor(0xfff3f5fc);
        ScrollView scroll=new ScrollView(this);LinearLayout box=column();
        box.setPadding(dp(20),dp(22),dp(20),0);root.addView(box,-1,-1);
        libraryScroll=scroll;scroll.setFillViewport(true);
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.mark);
        top.addView(logo,dp(40),dp(40));top.addView(text("  PureRef Look",22,ink,true));box.addView(top);
        gap(box,16);
        sourceRow(box,"打开文件",blue,v->openDrawer(lastRemote()),"设置",v->settings());
        gap(box,14);
        JSONArray list=new JSONArray();
        boolean canRefresh=false;
        for(JSONObject cached:offline.entries()){
            list.put(cached);
            if(cached.optString("account").startsWith("rsync://"))canRefresh=true;
        }
        JSONArray local=history();
        for(int i=0;i<local.length();i++)list.put(local.optJSONObject(i));
        LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(text("最近打开",18,ink,true),new LinearLayout.LayoutParams(0,-2,1));
        if(list.length()>0||!downloads.jobs.isEmpty()){
            bar.addView(text("左滑清理  ",12,muted,false));
        }
        box.addView(bar);gap(box,10);
        LinearLayout rows=column();rows.setPadding(0,0,0,dp(24));scroll.addView(rows);
        box.addView(canRefresh?new PullRefresh(this,scroll):scroll,new LinearLayout.LayoutParams(-1,0,1));
        ArrayList<Downloads.Job> tasks=new ArrayList<>(downloads.jobs.values());
        java.util.Collections.reverse(tasks);
        for(Downloads.Job job:tasks)downloadRow(rows,job);
        if(list.length()==0&&tasks.isEmpty()){
            TextView empty=text("暂无记录，打开地图后会显示在这里。",14,muted,false);
            empty.setGravity(Gravity.CENTER);empty.setBackground(bg(Color.WHITE,16));rows.addView(empty,-1,dp(100));
        }
        for(int i=0;i<list.length();i++){
            JSONObject item=list.optJSONObject(i);if(item==null)continue;
            if(downloads.jobs.containsKey(item.optString("uri")))continue;
            boolean cached=item.has("db");
            LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(10),dp(10),dp(10),dp(10));row.setBackground(bg(Color.WHITE,16));
            ImageView thumb=new ImageView(this);thumb.setBackground(bg(0xff1c1c1c,9));thumb.setClipToOutline(true);
            File preview=cached?offline.cover(item):thumbFile(item.optString("uri"));
            Bitmap image=BitmapFactory.decodeFile(preview.getPath());
            thumb.setImageBitmap(image);
            if(image==null&&cached){
                int page=serial;
                io.submit(()->{
                    if(page!=serial)return;
                    File source=offline.file(item);
                    try(Scene scene=Scene.cached(source,getCacheDir())){
                        if(!source.exists())return;
                        Bitmap restored=scene.saveCover(preview,false);
                        if(!source.exists())preview.delete();
                        else if(restored!=null)runOnUiThread(()->{
                            if(page==serial)thumb.setImageBitmap(restored);
                        });
                    }catch(Exception|OutOfMemoryError ignored){}
                });
            }
            row.addView(thumb,dp(84),dp(68));
            LinearLayout info=column();info.setPadding(dp(14),0,0,0);
            TextView name=text(item.optString("name"),16,ink,true);name.setSingleLine();name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            info.addView(name);gap(info,5);String desc=item.optString("desc");
            if(cached&&!item.optString("account").startsWith("rsync://"))
                desc=String.format(java.util.Locale.ROOT,"离线缓存 · %.1f MB",item.optLong("size")/1048576d);
            TextView description=text(desc,13,muted,false);
            description.setSingleLine();description.setEllipsize(android.text.TextUtils.TruncateAt.END);
            info.addView(description);
            row.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            if(cached){
                String state=item.optString("account").startsWith("rsync://")?item.optString("state"):"unknown";
                boolean stale=state.equals("changed"),gone=state.equals("missing"),same=state.equals("same");
                View badge;
                boolean conflict=state.equals("conflict"),pending=item.optBoolean("pending");
                String label=conflict?"同步冲突":pending?"待上传":stale?"有更新":gone?"远程已删除":same?"已同步":"未核对";
                if(pending&&!conflict){
                    ImageView upload=icon(R.drawable.upload,"上传",null);
                    upload.setBackground(bg(0xffeef0ff,16));badge=upload;
                }else if(same){
                    ImageView flash=icon(R.drawable.flash,"已同步",null);
                    badge=flash;
                }else{
                    TextView indicator=text(stale?"▲":gone?"!":"?",23,stale?0xffedb000:gone?0xffdb3548:muted,true);
                    indicator.setGravity(Gravity.CENTER);badge=indicator;
                }
                badge.setContentDescription(label);

                TextView detail=text(label+" · "+item.optString("path"),12,muted,false);
                detail.setSingleLine();detail.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                info.addView(detail);
                if(pending&&!conflict){
                    String key=item.optString("uri");
                    FrameLayout slot=new FrameLayout(this);
                    DownloadRing ring=new DownloadRing(this);
                    slot.addView(badge,-1,-1);slot.addView(ring,-1,-1);
                    row.addView(slot,dp(52),dp(52));
                    badge.setContentDescription("上传 "+item.optString("name"));
                    badge.setOnClickListener(v->{
                        if(browser!=null||offline.uploading.containsKey(key))return;
                        new AlertDialog.Builder(this).setTitle("上传修改？").setMessage(item.optString("name"))
                            .setNegativeButton("取消",null).setPositiveButton("确定",(dialog,which)->syncOne(key)).show();
                    });
                    java.util.function.IntConsumer render=percent->{
                        ring.setVisibility(percent<0?View.GONE:View.VISIBLE);
                        badge.setVisibility(percent<0?View.VISIBLE:View.GONE);
                        if(percent>=0){
                            ring.update(percent,100,false);ring.setContentDescription("上传进度 "+percent+"%");
                        }
                        detail.setText((percent<0?"待上传":percent<20?"核对中":percent<85?"上传中":"校验中")+" · "+item.optString("path"));
                    };
                    uploadViews.put(key,render);render.accept(offline.uploading.getOrDefault(key,-1));
                }else if(same){
                    FrameLayout slot=new FrameLayout(this);
                    slot.addView(badge,-1,-1);row.addView(slot,dp(48),dp(48));
                    checkIndicators.add(()->{
                        slot.removeAllViews();
                        ProgressBar progress=new ProgressBar(this,null,android.R.attr.progressBarStyleSmall);
                        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(blue));
                        progress.setContentDescription("正在检测");
                        slot.addView(progress,new FrameLayout.LayoutParams(dp(26),dp(26),Gravity.CENTER));
                        detail.setText("检测中 · "+item.optString("path"));
                    });
                }else row.addView(badge,dp(44),dp(48));
                row.setOnClickListener(v->{
                    if(browser!=null)return;
                    if(conflict){resolveConflict(item);return;}
                    if(!stale){openCached(item);return;}
                    new AlertDialog.Builder(this).setTitle("远程文件有更新").setMessage(item.optString("name"))
                        .setPositiveButton("下载新版",(d,n)->sync(item))
                        .setNegativeButton("打开缓存",(d,n)->openCached(item)).show();
                });
            }else row.setOnClickListener(v->{if(browser==null)open(Uri.parse(item.optString("uri")));});
            rows.addView(new SwipeRow(this,row,()->confirmRemove(item)),-1,-2);gap(rows,10);
        }
    }
    void confirmRemove(JSONObject item){
        if(browser!=null)return;
        if(item.optBoolean("pending")){alert("请先同步本地修改，再清理缓存。");return;}
        boolean cached=item.has("db");
        new AlertDialog.Builder(this).setTitle(cached?"清理此文件的缓存？":"移除此记录？")
            .setMessage((cached?item.optString("account")+item.optString("path"):item.optString("name"))+"\n"+(cached?"清理后无法离线打开，服务器文件不受影响。":"手机上的原文件会保留。"))
            .setNegativeButton("取消",null).setPositiveButton("确定",(d,n)->{
                if(cached){
                    io.submit(()->{
                        boolean removed=offline.remove(item);
                        runOnUiThread(()->{
                            if(!removed)Toast.makeText(this,"清理失败，请重试",Toast.LENGTH_SHORT).show();
                            if(atHome&&browser==null)home();
                        });
                    });
                    return;
                }else{
                    JSONArray list=history();
                    for(int j=0;j<list.length();j++)if(item.optString("uri").equals(list.optJSONObject(j).optString("uri"))){list.remove(j);break;}
                    prefs.edit().putString("recent",list.toString()).apply();forget(item,list);
                }
                home();
            }).show();
    }
    void downloadRow(LinearLayout rows,Downloads.Job job){
        LinearLayout row=new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10),dp(10),dp(10),dp(10));
        row.setBackground(bg(Color.WHITE,16));
        JSONObject old=offline.get(job.account,job.path);
        ImageView thumb=new ImageView(this);
        thumb.setBackground(bg(0xffeef0ff,9));thumb.setClipToOutline(true);
        thumb.setImageResource(R.drawable.mark);
        if(old!=null&&offline.cover(old).exists())thumb.setImageBitmap(BitmapFactory.decodeFile(offline.cover(old).getPath()));
        row.addView(thumb,dp(84),dp(68));
        LinearLayout info=column();info.setPadding(dp(14),0,0,0);
        TextView name=text(job.path.substring(job.path.lastIndexOf('/')+1),16,ink,true);
        name.setSingleLine();name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        info.addView(name);gap(info,5);
        TextView size=text("",13,muted,false),detail=text("",12,muted,false);
        size.setSingleLine();size.setAutoSizeTextTypeUniformWithConfiguration(9,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        info.addView(size);info.addView(detail);
        row.addView(info,new LinearLayout.LayoutParams(0,-2,1));
        DownloadRing ring=new DownloadRing(this);
        row.addView(ring,dp(48),dp(48));
        ring.setOnClickListener(v->job.toggle());
        job.render=()->{
            size.setText(String.format(java.util.Locale.ROOT,"%.1f MB / %.1f MB",job.done/1048576d,job.total/1048576d));
            detail.setText(job.state);
            ring.update(job.done,job.total,job.paused());
        };
        job.draw();
        rows.addView(new SwipeRow(this,row,()->{
            if(job.saving())return;
            job.remove();
            if(browser==null)finishSync(null);
            else {rows.removeView((View)row.getParent());deferredRefresh=true;}
        }),-1,-2);
        gap(rows,10);
    }
    boolean canPull(){return browser==null;}
    void sync(JSONObject update){
        if(browser!=null)return;
        if(update!=null){
            download(update.optString("account"),update.optString("path"),update.optLong("size"));
            return;
        }
        for(Runnable show:checkIndicators)show.run();
        browser=new RsyncBrowser(this);browser.sync(null);
    }
    private void syncOne(String key){
        if(browser!=null||!atHome)return;
        browser=new RsyncBrowser(this);browser.sync(key);
    }
    void promptConflict(){
        for(JSONObject entry:offline.entries())if("conflict".equals(entry.optString("state"))&&!entry.optBoolean("replace")){
            resolveConflict(entry);break;
        }
    }
    void resolveConflict(JSONObject item){
        boolean deleted=item.optLong("remoteTime")==-1;
        AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("同步冲突")
            .setMessage(item.optString("name")+(deleted?" 已从服务器删除。是否重新上传？":" 本地和服务器都已修改。选择保留的版本会覆盖另一份。"))
            .setNegativeButton("稍后处理",null)
            .setPositiveButton("保留本地",(d,w)->resolve(item,true));
        if(!deleted)dialog.setNeutralButton("保留远程",(d,w)->resolve(item,false));
        dialog.show();
    }
    void resolve(JSONObject item,boolean local){
        io.submit(()->{
            try{
                if(offline.resolve(item,local))runOnUiThread(()->{if(atHome)syncOne(item.optString("uri"));});
            }catch(Exception error){runOnUiThread(()->alert("同步状态已变化，请重新刷新"));}
        });
    }
    private final SharedPreferences.OnSharedPreferenceChangeListener uploadListener=(prefs,key)->{
        if(atHome&&browser==null&&drawer==null&&!isFinishing()&&key!=null&&libraryScroll!=null){
            JSONObject updated=null;
            try{updated=new JSONObject(prefs.getString(key,""));}catch(Exception ignored){}
            if(updated!=null&&(updated.optBoolean("uploaded")||"conflict".equals(updated.optString("state")))){
                finishSync(null);promptConflict();
            }
        }
    };
    protected void onStart(){
        super.onStart();offline.listener=uploadProgress;offline.store.registerOnSharedPreferenceChangeListener(uploadListener);
        if(atHome&&browser==null&&drawer==null&&libraryScroll!=null&&!uploadViews.isEmpty())finishSync(null);
    }
    protected void onStop(){
        if(offline.listener==uploadProgress)offline.listener=null;
        offline.store.unregisterOnSharedPreferenceChangeListener(uploadListener);super.onStop();
    }
    void openCached(JSONObject item){
        reset();openingCache=true;int task=serial;
        activeCache=item;
        root.addView(action("正在打开缓存 · 点击返回",0xff374562,v->home()));
        loading=io.submit(()->{
            try{
                Scene scene=Scene.cached(offline.file(item),getCacheDir());
                runOnUiThread(()->{if(task==serial)showBoard(scene);else scene.close();});
            }catch(Exception|OutOfMemoryError ex){
                runOnUiThread(()->{if(task==serial){home();alert("缓存无法读取，请从服务器重新下载。");}});
            }
        });
    }
    File thumbFile(String uri){return new File(getCacheDir(),"cover-"+Integer.toHexString(uri.hashCode())+".png");}
    Uri grantFor(Uri uri){
        if(!DocumentsContract.isTreeUri(uri))return uri;
        return DocumentsContract.buildTreeDocumentUri(uri.getAuthority(),DocumentsContract.getTreeDocumentId(uri));
    }
    void forget(JSONObject item,JSONArray retained){
        if(item==null)return;
        String u=item.optString("uri");thumbFile(u).delete();
        releaseUnused(grantFor(Uri.parse(u)),retained);
    }
    void releaseUnused(Uri grant,JSONArray retained){
        if(grant.toString().equals(prefs.getString("tree",null)))return;
        try{
            for(int i=0;i<retained.length();i++)
                if(grant.equals(grantFor(Uri.parse(retained.getJSONObject(i).getString("uri")))))return;
            getContentResolver().releasePersistableUriPermission(grant,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);}catch(Exception ignored){}
    }
    void remember(Uri uri,String name,Scene s){
        if(DocumentsContract.isTreeUri(uri)){
            try{getContentResolver().takePersistableUriPermission(grantFor(uri),Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);}
            catch(SecurityException ignored){}
        }
        try{
            JSONArray old=history(),next=new JSONArray();
            next.put(new JSONObject().put("uri",uri.toString()).put("name",name).put("desc",s.images+" 张图片   ·   "+s.notes+" 条笔记"));
            for(int i=0;i<old.length();i++){
                JSONObject item=old.getJSONObject(i);
                if(!uri.toString().equals(item.optString("uri"))){
                    next.put(item);
                }
            }
            prefs.edit().putString("recent",next.toString()).apply();
        }catch(Exception ignored){}
    }
    String filename(Uri uri){
        try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(c!=null&&c.moveToFirst()){
                int col=c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if(col>=0&&!c.isNull(col)&&!c.getString(col).isEmpty())return c.getString(col);
            }
        }catch(Exception ignored){}
        return new LocalEntry(uri.getLastPathSegment(),null).name;
    }
    void open(Uri uri){open(uri,null);}
    void open(Uri uri,String selectedName){
        reset();active=uri;
        final int task=serial;
        root.setBackgroundColor(0xff1c1c1c);
        LinearLayout box=column();box.setGravity(Gravity.CENTER);
        TextView status=text("正在打开文件…",16,Color.WHITE,false);
        box.addView(new ProgressBar(this));gap(box,16);box.addView(status);gap(box,16);
        box.addView(action("返回",0xff343946,v->home()));root.addView(box);
        loading=io.submit(()->{
            try{
                if(!"content".equals(uri.getScheme()))throw new IOException("请通过系统文件选择器打开 .pur 文件");
                String name=selectedName!=null?selectedName:filename(uri);
                Scene scene;
                try(InputStream in=getContentResolver().openInputStream(uri)){
                    if(in==null)throw new IOException("请检查文件访问权限");
                    scene=Scene.read(in,getCacheDir(),label->{
                        if(task!=serial)throw new CancellationException();
                        runOnUiThread(()->{if(task==serial)status.setText(label);});
                    });
                }
                if(task!=serial){scene.close();return;}
                scene.saveCover(thumbFile(uri.toString()),false);
                runOnUiThread(()->{
                    if(task!=serial){scene.close();return;}
                    remember(uri,name,scene);showBoard(scene);
                });
            }catch(Exception|OutOfMemoryError ex){
                String msg=ex instanceof IOException&&ex.getMessage()!=null?ex.getMessage():"请重新选择文件，或检查文件是否为完整的 PureRef 2.1 场景。";
                runOnUiThread(()->{if(task==serial){home();alert(msg);}});
            }
        });
    }
    void showBoard(Scene s){
        drawer=null;atHome=false;tracking=false;
        root.removeAllViews();
        board=new Board(this,s);root.addView(board);
        header=icon(R.drawable.back_board,"返回",v->onBackPressed());
        boardAction=icon(R.drawable.edit_board,"编辑",v->{if(editing)saveOriginal();else enterEdit();});
        boardAction.setVisibility(s.editable()?View.VISIBLE:View.GONE);
        overlay(header,Gravity.TOP|Gravity.START);
        overlay(boardAction,Gravity.TOP|Gravity.END);
        historyTools=new LinearLayout(this);
        undoButton=icon(R.drawable.undo_edit,"撤销",v->step(false));
        redoButton=icon(R.drawable.redo_edit,"重做",v->step(true));
        historyTools.addView(undoButton,dp(52),dp(48));
        historyTools.addView(redoButton,dp(52),dp(48));
        overlay(historyTools,Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        viewTools=column();
        viewPlus=icon(R.drawable.zoom_in_step,"放大视图",v->board.zoomView(1.6f));
        viewMinus=icon(R.drawable.zoom_out_step,"缩小视图",v->board.zoomView(.4f));
        viewTools.addView(viewPlus,dp(48),dp(52));
        viewTools.addView(viewMinus,dp(48),dp(52));
        zoomSelection=icon(R.drawable.zoom_selection,"放大查看选中图层",v->{if(!editBusy)board.focusSelection();});
        viewTools.addView(zoomSelection,dp(48),dp(52));
        viewTools.addView(icon(R.drawable.overview,"缩小至总览",v->{
            if(!editBusy&&!board.manipulating())board.fit();
        }),dp(48),dp(52));
        overlay(viewTools,Gravity.BOTTOM|Gravity.END);
        footer=new LinearLayout(this);
        footer.addView(icon(R.drawable.picture,"添加图片",v->pickImage()),dp(48),dp(52));
        footer.addView(icon(R.drawable.add_text,"添加文字",v->textDialog(null)),dp(48),dp(52));
        editNoteButton=icon(R.drawable.edit_text,"修改选中文字",v->textDialog(board.selected));
        deleteButton=icon(R.drawable.delete_layer,"删除选中图层",v->confirmDelete());
        footer.addView(editNoteButton,dp(48),dp(52));
        footer.addView(deleteButton,dp(48),dp(52));
        overlay(footer,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        selectionChanged();
    }
    private void overlay(View view,int gravity){
        int size=view instanceof ImageView?dp(48):ViewGroup.LayoutParams.WRAP_CONTENT;
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(size,size,gravity);
        lp.setMargins(dp(8),dp(8),dp(8),dp(12));root.addView(view,lp);
    }
    private void confirmDelete(){
        Board target=board;
        if(!editing||editBusy||target==null||target.manipulating()||target.selected==null)return;
        Scene.Item item=target.selected;
        AlertDialog dialog=new AlertDialog.Builder(this)
            .setTitle(item.note==null?"删除这张图片？":"删除这条文字？")
            .setNegativeButton("取消",null)
            .setPositiveButton("删除",(d,which)->{
                if(board!=target||!editing||editBusy||target.selected!=item)return;
                target.scene.delete(item);
                target.select(null);target.refreshFitScale();
            }).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(0xffff8989);
    }
    private void step(boolean forward){
        if(editBusy||board.manipulating())return;
        Scene scene=board.scene;
        if(forward ? !scene.canRedo() : !scene.dirty())return;
        board.select(scene.step(forward));
        board.refreshFitScale();
    }
    private ImageView icon(int resource,String label,View.OnClickListener click){
        ImageView icon=new ImageView(this);
        icon.setImageResource(resource);icon.setContentDescription(label);
        icon.setScaleType(ImageView.ScaleType.CENTER);
        if(click!=null){
            icon.setOnClickListener(click);
            icon.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x44ffffff),null,bg(Color.WHITE,14)));
        }
        return icon;
    }
    private void updateBoardAction(){
        int resource=editBusy?R.drawable.busy_board:editing?R.drawable.done_board:R.drawable.edit_board;
        String label=editBusy?"处理中":editing?"保存并完成编辑":"编辑";
        boardAction.setImageResource(resource);
        boardAction.setContentDescription(label);
        boardAction.setEnabled(!editBusy);
    }
    void enterEdit(){
        if(board==null||!board.scene.editable())return;
        editing=true;updateBoardAction();selectionChanged();
    }
    private void available(ImageView button,boolean enabled){
        button.setEnabled(enabled);
        button.setAlpha(enabled?1f:.28f);
    }
    void selectionChanged(){
        if(board==null||footer==null)return;
        boolean selected=editing&&board.selected!=null;
        footer.setVisibility(editing?View.VISIBLE:View.GONE);
        historyTools.setVisibility(editing?View.VISIBLE:View.GONE);
        viewPlus.setVisibility(editing?View.VISIBLE:View.GONE);
        viewMinus.setVisibility(editing?View.VISIBLE:View.GONE);
        zoomSelection.setVisibility(selected?View.VISIBLE:View.GONE);
        deleteButton.setVisibility(selected?View.VISIBLE:View.GONE);
        editNoteButton.setVisibility(selected&&board.selected.note!=null?View.VISIBLE:View.GONE);
        available(undoButton,editing&&!editBusy&&board.scene.dirty());
        available(redoButton,editing&&!editBusy&&board.scene.canRedo());
    }
    void leaveEdit(){
        if(editBusy||board==null||board.manipulating())return;
        if(board.scene.dirty()){
            new AlertDialog.Builder(this).setTitle("保存为旧版 .pur？")
                .setNegativeButton("取消",null)
                .setPositiveButton("保存",(d,w)->saveOriginal())
                .setNeutralButton("放弃",(d,w)->home()).show();
            return;
        }
        finishEdit();
    }
    private void finishEdit(){
        editing=false;
        if(board!=null){board.scene.markSaved();board.select(null);}
        updateBoardAction();
    }
    private interface EditWork { Scene.Item run() throws Exception; }
    private void runEdit(Board target,String error,EditWork work,Runnable rollback){
        editBusy=true;
        updateBoardAction();selectionChanged();
        io.submit(()->{
            Scene.Item result=null;
            boolean ok=false;
            try{result=work.run();ok=true;}
            catch(Exception|OutOfMemoryError ex){android.util.Log.w("PureRefLook",error,ex);}
            Scene.Item selected=result;boolean success=ok;
            runOnUiThread(()->{
                if(board!=target)return;
                editBusy=false;updateBoardAction();selectionChanged();
                if(success&&selected!=null){target.refreshFitScale();target.select(selected);}
                if(!success){
                    if(rollback!=null)rollback.run();
                    Toast.makeText(this,error,Toast.LENGTH_LONG).show();
                }
                target.invalidate();
            });
        });
    }
    void persistTransform(Scene.Item item,Matrix original){
        Board target=board;Matrix preview=new Matrix(item.transform);
        runEdit(target,"无法保存图层位置",()->{
            target.scene.updateTransform(item,preview);return item;
        },()->target.preview(item,original));
    }
    void pickImage(){
        if(editBusy)return;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try{startActivityForResult(intent,12);}catch(ActivityNotFoundException ex){alert("未找到系统图片选择器");}
    }
    void addImage(Uri uri){
        Board target=board;if(target==null||!editing||editBusy||target.zoom<=0)return;
        float x=target.cx,y=target.cy,size=target.insertionSize();
        runEdit(target,"添加图片失败，请检查图片格式或剩余空间",()->{
            try(InputStream in=getContentResolver().openInputStream(uri)){
                if(in==null)throw new IOException("无法读取图片");
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                byte[] buffer=new byte[131072];int n;
                while((n=in.read(buffer))!=-1)out.write(buffer,0,n);
                return target.scene.addImage(out.toByteArray(),filename(uri),x,y,size);
            }
        },null);
    }
    void textDialog(Scene.Item item){
        if(editBusy)return;
        EditText input=new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setTextSize(19);input.setMinLines(3);input.setMaxLines(9);input.setGravity(Gravity.TOP|Gravity.START);
        int pad=dp(20);input.setPadding(pad,pad,pad,pad);
        String previous=item==null?"":item.note.getText().toString().replaceFirst("\\n{1,2}$","");
        input.setText(previous);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(item==null?"添加文字":"修改文字")
            .setView(input).setNegativeButton("取消",null).setPositiveButton("确定",null).create();
        dialog.show();
        dialog.getWindow().setLayout((int)(root.getWidth()*.96f),ViewGroup.LayoutParams.WRAP_CONTENT);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String value=input.getText().toString();
            if(value.trim().isEmpty()){input.setError("请输入文字");return;}
            dialog.dismiss();
            if(item!=null&&value.equals(previous))return;
            Board target=board;if(target==null||target.zoom<=0)return;
            float x=target.cx,y=target.cy;
            float screenFont=Math.max(dp(19),Math.min(dp(26),target.getWidth()*.058f));
            float scale=screenFont/(12*target.zoom);
            if(item!=null){
                float[] axis={1,0};item.world.mapVectors(axis);
                scale=Math.max(.0001f,(float)Math.hypot(axis[0],axis[1]));
            }
            float factor=scale,maxWidth=target.getWidth()*.80f/(target.zoom*factor);
            runEdit(target,"无法保存文字",()->{
                if(item==null)return target.scene.addNote(value,x,y,maxWidth,factor);
                target.scene.updateNote(item,value,maxWidth);return item;
            },null);
        });
    }
    void saveOriginal(){
        if(board==null||editBusy)return;
        if(!editing||board.manipulating())return;
        if(!board.scene.dirty()){finishEdit();return;}
        if(activeCache!=null){saveCached();return;}
        if(active==null)return;
        Uri source=active;
        if(checkUriPermission(source,android.os.Process.myPid(),android.os.Process.myUid(),
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            choosePurSave();
            return;
        }
        savePur(source);
    }
    void saveCached(){
        if(board==null||activeCache==null||editBusy)return;
        Board target=board;JSONObject entry=activeCache;
        runEdit(target,"保存缓存失败，请检查剩余空间",()->{
            offline.saveEdit(entry,target.scene);
            runOnUiThread(()->{if(board==target)finishEdit();});
            return null;
        },null);
    }
    void choosePurSave(){
        if(board==null||editBusy)return;
        String name="PureRef-edited.pur";
        if(active!=null){String original=filename(active);int dot=original.lastIndexOf('.');name=(dot>0?original.substring(0,dot):original)+"-edited.pur";}
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/x-pureref").putExtra(Intent.EXTRA_TITLE,name);
        try{startActivityForResult(intent,13);}catch(ActivityNotFoundException ex){alert("未找到系统保存位置");}
    }
    void savePur(Uri uri){
        Board target=board;if(target==null||!editing||editBusy)return;
        runEdit(target,"保存失败，请检查输出位置和剩余空间",()->{
            File staged=File.createTempFile("pur-save-", ".pur",getCacheDir());
            try{
                target.scene.writePur(staged);
                try(InputStream in=new FileInputStream(staged);
                    OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                    if(out==null)throw new IOException("无法打开输出文件");
                    byte[] buffer=new byte[131072];int count;
                    while((count=in.read(buffer))!=-1)out.write(buffer,0,count);
                }
            }finally{staged.delete();}
            target.scene.markSaved();
            if(!uri.equals(active)){
                active=uri;
                try{getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);}catch(SecurityException ignored){}
            }
            target.scene.saveCover(thumbFile(uri.toString()),true);
            remember(uri,filename(uri),target.scene);
            runOnUiThread(()->{if(board==target)finishEdit();});
            return null;
        },null);
    }
    void toggle(){
        if(board==null||editing)return;
        int visibility=viewTools.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE;
        header.setVisibility(visibility);viewTools.setVisibility(visibility);
        if(board.scene.editable())boardAction.setVisibility(visibility);
    }
    public void onBackPressed(){
        if(editBusy)return;
        if(editing){leaveEdit();return;}
        if(drawer!=null){
            if(localBrowser!=null&&localBrowser.up())return;
            if(browser!=null&&browser.up())return;
            drawer.close();return;
        }
        if(browser!=null)browser.back();else if(active!=null||openingCache)home();else super.onBackPressed();}
    protected void onDestroy(){downloads.close();disconnect();reset();io.shutdownNow();super.onDestroy();}
}
