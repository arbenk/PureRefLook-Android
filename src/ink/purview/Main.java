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
    private View header,footer;
    FrameLayout root;
    private RsyncBrowser browser;
    volatile int serial;
    private Uri active;
    Future<?> loading;
    SharedPreferences prefs;
    FileDrawer drawer;
    LocalBrowser localBrowser;
    boolean atHome,tracking,dragging;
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
        offline=new Offline(this);
        prefs=getSharedPreferences("library",MODE_PRIVATE);
        root=new FrameLayout(this);
        root.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            return i.consumeSystemWindowInsets();
        });
        setContentView(root);
        Uri uri=saved!=null?saved.getParcelable("uri"):getIntent().getData();
        if(uri!=null)open(uri);else home();
    }
    protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);state.putParcelable("uri",active);
    }
    void picker(){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if(localBrowser!=null&&localBrowser.tree!=null&&!localBrowser.trail.isEmpty()){
            ArrayList<String> path=localBrowser.trail;
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI,DocumentsContract.buildDocumentUriUsingTree(localBrowser.tree,path.get(path.size()-1)));
        }
        try{startActivityForResult(intent,10);}catch(ActivityNotFoundException ex){alert("未找到系统文件选择器");}
    }
    protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(req==11&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            if(drawer==null)openDrawer(false);
            if(localBrowser!=null)localBrowser.start(data.getData());
            return;
        }
        if(req==10&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            Uri uri=data.getData();
            try{getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(SecurityException ignored){}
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
        atHome=false;drawer=null;localBrowser=null;tracking=false;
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
    void library(){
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
            thumb.setImageBitmap(BitmapFactory.decodeFile((cached?offline.cover(item):thumbFile(item.optString("uri"))).getPath()));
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
                if(same){
                    ImageView flash=new ImageView(this);flash.setImageResource(R.drawable.flash);
                    flash.setScaleType(ImageView.ScaleType.CENTER);badge=flash;
                }else{
                    TextView indicator=text(stale?"▲":gone?"!":"?",23,stale?0xffedb000:gone?0xffdb3548:muted,true);
                    indicator.setGravity(Gravity.CENTER);badge=indicator;
                }
                badge.setContentDescription(stale?"有更新":gone?"远程已删除":same?"已缓存":"未核对");
                row.addView(badge,dp(44),dp(48));
                TextView detail=text((stale?"有更新":gone?"远程已删除":same?"已缓存":"未核对")+" · "+item.optString("path"),12,muted,false);
                detail.setSingleLine();detail.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                info.addView(detail);
                row.setOnClickListener(v->{
                    if(browser!=null)return;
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
        boolean cached=item.has("db");
        new AlertDialog.Builder(this).setTitle(cached?"清理此文件的缓存？":"移除此记录？")
            .setMessage((cached?item.optString("account")+item.optString("path"):item.optString("name"))+"\n"+(cached?"清理后无法离线打开，服务器文件不受影响。":"手机上的原文件会保留。"))
            .setNegativeButton("取消",null).setPositiveButton("确定",(d,n)->{
                if(cached){
                    if(!offline.remove(item)){Toast.makeText(this,"清理失败，请重试",Toast.LENGTH_SHORT).show();return;}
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
        browser=new RsyncBrowser(this);browser.sync();
    }
    void openCached(JSONObject item){
        reset();openingCache=true;int task=serial;
        root.addView(action("正在打开缓存 · 点击返回",0xff374562,v->home()));
        loading=io.submit(()->{
            try{
                Scene scene=Scene.cached(offline.file(item));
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
            getContentResolver().releasePersistableUriPermission(grant,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}
    }
    void remember(Uri uri,String name,Scene s){
        if(DocumentsContract.isTreeUri(uri)){
            try{getContentResolver().takePersistableUriPermission(grantFor(uri),Intent.FLAG_GRANT_READ_URI_PERMISSION);}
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
                if(scene.cover!=null)try(FileOutputStream out=new FileOutputStream(thumbFile(uri.toString()))){
                    scene.cover.compress(Bitmap.CompressFormat.PNG,100,out);
                }catch(IOException ignored){}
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
        header=action(browser==null?"‹  图库":"‹  服务器",0xee303343,v->onBackPressed());
        FrameLayout.LayoutParams hp=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.START);
        hp.setMargins(dp(12),dp(12),0,0);root.addView(header,hp);
        LinearLayout tools=new LinearLayout(this);tools.setBackground(bg(0xee303343,16));
        tools.addView(action("总览",0,v->board.fit()));
        TextView focus=action("最大",0,v->board.focus(board.getWidth()/2f,board.getHeight()/2f));
        focus.setContentDescription("最大，居中显示最近图片");tools.addView(focus);
        FrameLayout.LayoutParams fp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        fp.bottomMargin=dp(16);root.addView(tools,fp);footer=tools;
        if(!prefs.getBoolean("seen",false)){
            Toast.makeText(this,"双指缩放，双击看图，单击隐藏工具栏",Toast.LENGTH_LONG).show();
            prefs.edit().putBoolean("seen",true).apply();
        }
    }
    void toggle(){
        if(board==null)return;
        int visibility=footer.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE;
        header.setVisibility(visibility);footer.setVisibility(visibility);
    }
    public void onBackPressed(){
        if(drawer!=null){
            if(localBrowser!=null&&localBrowser.up())return;
            if(browser!=null&&browser.up())return;
            drawer.close();return;
        }
        if(browser!=null)browser.back();else if(active!=null||openingCache)home();else super.onBackPressed();}
    protected void onDestroy(){downloads.close();disconnect();reset();io.shutdownNow();super.onDestroy();}
}
