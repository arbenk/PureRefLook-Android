package ink.purview;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import android.os.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

final class RsyncBrowser {
    private final Main main;
    private final SharedPreferences prefs;
    private final Remote client=new Remote();
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final int ink=0xff192137,blue=0xff5664df,muted=0xff687691;
    private String directory,account;
    private boolean syncing;
    private volatile int generation;
    private volatile boolean stopped;
    private boolean form=true,busy;
    private LinearLayout box;

    RsyncBrowser(Main host){main=host;prefs=host.getSharedPreferences("rsyncSources",Context.MODE_PRIVATE);}
    void close(){
        stopped=true;generation++;

        io.shutdownNow();
        new Thread(client::close,"disconnect-rsync").start();
    }
    boolean up(){
        if(form||busy||directory==null||directory.equals("/"))return false;
        list(parent(directory));return true;
    }
    void back(){
        if(syncing||form||busy){main.home();return;}
        if(main.showingBoard()){
            main.library();main.attachDrawer();main.drawer.select(true);main.drawer.reveal();
            list(directory);return;
        }
        if(directory==null||directory.equals("/")){main.home();return;}
        list(parent(directory));
    }
    String parent(String p){
        int end=p.lastIndexOf('/');
        return end<=0?"/":p.substring(0,end);
    }
    private void screen(String title){
        FileDrawer panel=main.drawer;
        if(panel==null){main.reset();main.root.setBackgroundColor(0xfff3f5fc);}
        ScrollView scroll=new ScrollView(main);box=main.column();
        box.setPadding(main.dp(18),main.dp(18),main.dp(18),main.dp(24));
        scroll.addView(box);if(panel==null)main.root.addView(scroll);else panel.show(scroll);
        LinearLayout top=new LinearLayout(main);top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(main.text(title,22,ink,true),new LinearLayout.LayoutParams(0,-2,1));
        TextView quit=main.text(form||syncing?"返回":"关闭",15,blue,true);
        quit.setMinHeight(main.dp(46));quit.setOnClickListener(v->{if(panel!=null)panel.close();else main.home();});top.addView(quit);box.addView(top);
        main.gap(box,14);
    }
    private final LinkedHashMap<String,ConnectionProfile> sources=new LinkedHashMap<>();
    private boolean browse;
    private String current;
    private int unreadable;
    private void loadSources(){
        sources.clear();unreadable=0;
        for(Map.Entry<String,?> e:prefs.getAll().entrySet()){
            if(!e.getKey().startsWith("source."))continue;
            try{sources.put(e.getKey(),ConnectionProfile.load((String)e.getValue()));}
            catch(Exception ex){unreadable++;}
        }
    }
    void configure(boolean browse){
        this.browse=browse;form=true;screen("rsync 连接源");
        int token=++generation;
        io.execute(()->{
            loadSources();
            post(token,()->{
                String last=prefs.getString("last","");
                if(browse&&main.resumeLocation()&&sources.containsKey(last))connect(last);
                else if(browse&&sources.size()==1)connect(sources.keySet().iterator().next());
                else if(sources.isEmpty()&&unreadable==0)edit(null);
                else choose();
            });
        });
    }
    void choose(){
        form=true;busy=false;directory=null;screen("rsync 连接源");
        if(unreadable>0)box.addView(main.text("部分连接无法解密，请重新添加。",13,muted,false));
        for(Map.Entry<String,ConnectionProfile> e:sources.entrySet()){
            String id=e.getKey();ConnectionProfile p=e.getValue();
            LinearLayout card=new LinearLayout(main);card.setGravity(Gravity.CENTER_VERTICAL);card.setBackground(main.bg(Color.WHITE,14));
            int margin=main.dp(14);card.setPadding(margin,margin,margin,margin);
            LinearLayout detail=main.column();
            detail.addView(main.text(p.module,17,ink,true));
            detail.addView(main.text((p.user.isEmpty()?"":p.user+"@")+p.host+":"+p.port,13,muted,false));
            card.addView(detail,new LinearLayout.LayoutParams(0,-2,1));card.setOnClickListener(v->connect(id));
            TextView edit=main.text("编辑",14,blue,true);edit.setGravity(Gravity.CENTER);
            edit.setOnClickListener(v->edit(id));card.addView(edit,main.dp(54),main.dp(46));
            box.addView(card);main.gap(box,10);
        }
        box.addView(main.action("＋ 添加连接源",blue,v->edit(null)),-1,main.dp(48));
    }
    EditText field(String label,String value,String hint,int type){
        box.addView(main.text(label,13,muted,false));main.gap(box,4);
        EditText f=new EditText(main);f.setSingleLine();f.setSaveEnabled(false);f.setInputType(type);
        f.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);f.setTextColor(ink);f.setHintTextColor(muted);
        f.setBackground(main.bg(Color.WHITE,12));f.setPadding(main.dp(12),0,main.dp(12),0);
        f.setTextSize(16);f.setHint(hint);f.setText(value);
        box.addView(f,-1,main.dp(46));main.gap(box,10);return f;
    }
    String value(EditText f){return f.getText().toString().trim();}
    void edit(String id){
        form=true;screen(id==null?"添加连接源":"编辑连接源");
        ConnectionProfile old=sources.get(id);
        int plain=InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        EditText host=field("服务器地址",old==null?"":old.host,"主机名或 IP",plain);
        EditText port=field("端口",old==null?"873":String.valueOf(old.port),"873",InputType.TYPE_CLASS_NUMBER);
        EditText user=field("账号",old==null?"":old.user,"可选",plain);
        EditText pass=field("密码",old==null?"":old.password,"可选",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText module=field("模块名称",old==null?"":old.module,"模块名称",plain);
        if(old!=null){
            android.text.TextWatcher watcher=new android.text.TextWatcher(){
                public void beforeTextChanged(CharSequence t,int s,int c,int a){}
                public void onTextChanged(CharSequence t,int s,int b,int c){
                    if(pass.getText().toString().equals(old.password))pass.setText("");
                }
                public void afterTextChanged(android.text.Editable t){}
            };
            host.addTextChangedListener(watcher);port.addTextChangedListener(watcher);user.addTextChangedListener(watcher);
        }
        box.addView(main.text("仅用于可信局域网或 VPN。rsync 模块传输不加密。",12,muted,false));
        main.gap(box,12);
        TextView save=main.action(browse?"保存并连接":"保存连接源",blue,null);
        save.setOnClickListener(v->{
            String h=value(host),u=value(user),secret=pass.getText().toString(),m=value(module);
            int number;
            try{number=Integer.parseInt(value(port));if(number<1||number>65535)throw new NumberFormatException();}
            catch(Exception e){port.setError("请输入 1 到 65535");return;}
            if(h.isEmpty()||h.matches("(?s).*[\\s/@\\\\].*")){host.setError("仅填写主机名或 IP");return;}
            if(u.matches("(?s).*[\\s\\p{Cntrl}@].*")||u.isEmpty()&&!secret.isEmpty()){user.setError("请检查账号");return;}
            if(!Remote.valid(m)||m.startsWith("#")){module.setError("仅填写模块名称，不含路径或方括号");return;}
            ConnectionProfile profile=new ConnectionProfile(h,number,u,secret,m);
            for(Map.Entry<String,ConnectionProfile> entry:sources.entrySet())
                if(!entry.getKey().equals(id)&&entry.getValue().id().equals(profile.id())){module.setError("该连接源已存在，请编辑原连接");return;}
            String target=id==null?"source."+UUID.randomUUID():id;
            android.view.inputmethod.InputMethodManager keyboard=(android.view.inputmethod.InputMethodManager)main.getSystemService(Context.INPUT_METHOD_SERVICE);
            if(keyboard!=null)keyboard.hideSoftInputFromWindow(pass.getWindowToken(),0);
            save.setEnabled(false);int token=++generation;
            io.execute(()->{
                try{
                    String data=profile.save();
                    post(token,()->{
                        prefs.edit().putString(target,data).apply();sources.put(target,profile);
                        pass.setText("");if(browse)connect(target);else choose();
                    });
                }catch(Exception ex){post(token,()->{save.setEnabled(true);main.alert("无法加密保存连接源");});}
            });
        });
        box.addView(save,-1,main.dp(48));
        TextView cancel=main.text("取消",15,blue,true);cancel.setGravity(Gravity.CENTER);
        cancel.setOnClickListener(v->{generation++;if(sources.isEmpty())main.home();else choose();});
        box.addView(cancel,-1,main.dp(48));
        if(old!=null){
            TextView remove=main.text("删除连接源",14,0xffc43b48,true);remove.setGravity(Gravity.CENTER);
            remove.setOnClickListener(v->new AlertDialog.Builder(main).setTitle("删除 "+old.module+"？")
                .setMessage("保留本地缓存和服务器文件。").setNegativeButton("取消",null)
                .setPositiveButton("删除",(dialog,index)->{
                    generation++;prefs.edit().remove(id).apply();sources.remove(id);
                    locations().edit().remove(old.id()).apply();choose();
                }).show());
            box.addView(remove,-1,main.dp(48));
        }
    }
    private void connect(String key){
        ConnectionProfile profile=sources.get(key);
        current=key;account=profile.id();client.connect(profile);form=false;directory=null;
        if(main.drawer==null){
            main.library();main.attachDrawer();main.drawer.select(true);main.drawer.reveal();
        }
        browse=true;
        list(main.resumeLocation()?locations().getString(account,"/"):"/");
    }
    private TextView status;
    private int loading(String label){
        int token=++generation;busy=true;screen("rsync");
        status=main.text(label,15,ink,true);box.addView(status);main.gap(box,16);
        box.addView(new ProgressBar(main));return token;
    }
    private void post(int token,Runnable r){
        main.runOnUiThread(()->{if(!stopped&&generation==token)r.run();});
    }
    void row(String name,String detail,Runnable action){
        LinearLayout r=main.column();r.setBackground(main.bg(Color.WHITE,12));
        int pad=main.dp(15);r.setPadding(pad,pad,pad,pad);
        r.addView(main.text(name,16,ink,true));main.gap(r,4);r.addView(main.text(detail,13,muted,false));
        r.setOnClickListener(v->action.run());box.addView(r);main.gap(box,9);
    }
    void nav(LinearLayout bar,String label,Runnable run){
        TextView button=main.text(label,13,blue,true);
        button.setGravity(Gravity.CENTER);button.setBackground(main.bg(Color.WHITE,10));
        if(bar.getChildCount()>0)bar.addView(new Space(main),main.dp(6),1);
        button.setOnClickListener(v->run.run());
        bar.addView(button,new LinearLayout.LayoutParams(0,main.dp(46),1));
    }
    private SharedPreferences locations(){return main.getSharedPreferences("locations",Context.MODE_PRIVATE);}
    void list(String path){
        int token=loading("正在读取目录…");
        io.execute(()->{
            try{
                List<Remote.Entry> entries;
                synchronized(client){entries=client.list(path);}
                Map<String,String> names=new HashMap<>();
                for(Remote.Entry e:entries)if(e.name.equals("index.html")&&e.size<=4194304){
                    try{
                        String html=client.text(Remote.join(path,e.name),4194304);
                        String marker="<script id=\"pureref-look-v1\" type=\"application/json\">";
                        int start=html.indexOf(marker);
                        if(start<0)continue;
                        int end=html.indexOf("</script>",start);
                        JSONArray rows=new JSONObject(html.substring(start+marker.length(),end)).getJSONArray("rows");
                        for(int j=0;j<rows.length();j++){
                            JSONObject item=rows.getJSONObject(j);
                            names.put(item.getString("id"),item.getString("title")+"   ·   V"+item.getInt("version"));
                        }
                    }catch(Exception ignored){}
                }
                post(token,()->{
                    if(main.resumeLocation()){
                        locations().edit().putString(account,path).apply();prefs.edit().putString("last",current).apply();
                        main.prefs.edit().putBoolean("remote",true).apply();
                    }
                    busy=false;directory=path;screen(sources.get(current).module);
                    box.addView(main.text(path,14,muted,false));main.gap(box,14);
                    LinearLayout bar=new LinearLayout(main);
                    if(!path.equals("/"))nav(bar,"↑ 上一级",()->list(parent(path)));
                    if(!path.equals("/")&&!parent(path).equals("/"))nav(bar,"根目录",()->list("/"));

                    nav(bar,"切换源",this::choose);
                    nav(bar,"刷新",()->list(path));
                    box.addView(bar);main.gap(box,12);
                    int visible=0;
                    for(Remote.Entry e:entries){
                        String full=Remote.join(path,e.name);
                        if(e.directory){
                            row(e.name,names.containsKey(e.name)?"文件夹  ›  "+names.get(e.name):"文件夹  ›",()->list(full));
                        }else if(e.name.equals("layout.json"))row("查看此地图","已发布地图",()->openPublished(path));
                        else if(e.name.toLowerCase(Locale.ROOT).endsWith(".pur"))row(e.name,String.format(Locale.ROOT,"%.2f MB  ·  PureRef",e.size/1048576d),()->main.download(account,full,e.size));
                        else continue;
                        visible++;
                    }
                    if(visible==0)box.addView(main.text("此处没有文件夹或可查看的地图",14,muted,false));
                });
            }catch(Exception e){
                post(token,()->{
                    if(directory==null&&!path.equals("/")){
                        list("/");return;
                    }
                    busy=false;screen("目录不可用");
                    box.addView(main.text(e instanceof IOException&&e.getMessage()!=null?e.getMessage():"请检查服务器、端口和模块名称",14,muted,false));
                    main.gap(box,12);
                    if(directory!=null&&!directory.equals(path))row("返回原目录",directory,()->list(directory));
                    row("重试",path,()->list(path));
                    row("编辑连接源",sources.get(current).module,()->edit(current));
                    row("切换连接源","选择或添加其他模块",this::choose);
                });
            }
        });
    }
    static ConnectionProfile source(Context host,String account){
        SharedPreferences prefs=host.getSharedPreferences("rsyncSources",Context.MODE_PRIVATE);
        for(Map.Entry<String,?> entry:prefs.getAll().entrySet()){
            if(!entry.getKey().startsWith("source."))continue;
            try{
                ConnectionProfile p=ConnectionProfile.load((String)entry.getValue());
                if(account.equals(p.id()))return p;
            }catch(Exception ignored){}
        }
        return null;
    }
    void sync(String only){
        long started=SystemClock.uptimeMillis();
        boolean uploadOnPull=main.prefs.getBoolean("pullUpload",false);
        syncing=true;form=false;
        int token=++generation;
        boolean auto=main.prefs.getBoolean("autoDownload",false);
        Set<String> pending=new HashSet<>(main.downloads.jobs.keySet());
        io.execute(()->{
            try{
                loadSources();
                Map<String,ConnectionProfile> byAccount=new HashMap<>();
                for(ConnectionProfile profile:sources.values())byAccount.put(profile.id(),profile);
                List<Runnable> updates=new ArrayList<>();
                boolean delayed=false;
                Map<String,List<JSONObject>> groups=new LinkedHashMap<>();
                for(JSONObject item:main.offline.entries()){
                    if(stopped)return;
                    if(only!=null&&!only.equals(item.optString("uri")))continue;
                    String src=item.optString("account");
                    if(pending.contains(item.optString("uri"))||!src.startsWith("rsync://"))continue;
                    if(item.optBoolean("pending")){
                        if(item.optBoolean("replace")){
                            updates.add(()->main.downloads.add(src,item.optString("path"),item.optLong("remoteSize")));
                        }else if(only!=null||uploadOnPull)try(Remote upload=new Remote()){
                            main.offline.push(main,item,upload);
                        }catch(Exception failure){delayed=true;UploadJob.schedule(main);}
                        continue;
                    }
                    if(only!=null)continue;
                    String dir=parent(item.getString("path"));
                    groups.computeIfAbsent(Offline.key(src,dir),k->new ArrayList<>()).add(item);
                }
                for(List<JSONObject> items:groups.values()){
                    if(stopped)return;
                    JSONObject first=items.get(0);
                    ConnectionProfile p=byAccount.get(first.getString("account"));
                    Map<String,Remote.Stamp> files=new HashMap<>();boolean ok=false;
                    if(p!=null)try{
                        client.connect(p);
                        for(Remote.Entry e:client.list(parent(first.getString("path"))))
                            if(!e.directory)files.put(e.name,new Remote.Stamp(e.size,e.time));
                        ok=true;
                    }catch(Exception ignored){}
                    for(JSONObject item:items){
                        if(stopped)return;
                        String state=ok?Offline.state(item,files.get(item.getString("name"))):"unknown";
                        main.offline.mark(item,state);
                        if(auto&&state.equals("changed")){
                            String src=item.getString("account"),path=item.getString("path");
                            long size=files.get(item.getString("name")).size;
                            updates.add(()->main.downloads.add(src,path,size));
                        }
                    }
                }
                boolean retry=delayed;
                if(only==null&&!groups.isEmpty()){
                    long remaining=350-(SystemClock.uptimeMillis()-started);
                    if(remaining>0)Thread.sleep(remaining);
                }
                post(token,()->{
                    if(retry)Toast.makeText(main,"上传未完成，将联网重试。请检查连接源和写入权限。",Toast.LENGTH_LONG).show();
                    for(Runnable update:updates)update.run();
                    main.finishSync(null);main.promptConflict();
                });
            }catch(Exception|OutOfMemoryError error){
                post(token,()->main.finishSync(error instanceof IOException&&error.getMessage()!=null?error.getMessage():"请检查连接源、文件格式和剩余空间。"));
            }
        });
    }
    void openPublished(String path){
        int token=loading("正在读取地图布局…");
        io.execute(()->{
            try{
                Scene scene=new Published(client,path).read();
                main.runOnUiThread(()->{
                    if(stopped||generation!=token){scene.close();return;}
                    busy=false;main.showBoard(scene);
                });
            }catch(Exception|OutOfMemoryError e){
                post(token,()->{if(syncing)main.home();else list(directory);main.alert(e instanceof IOException&&e.getMessage()!=null?e.getMessage():"请确认文件完整、格式受支持且连接正常。");});
            }
        });
    }
}
