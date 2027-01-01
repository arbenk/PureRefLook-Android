package ink.purview;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

// UI owns the job list. One worker owns staging files, including paused partials.
final class Downloads {
    final LinkedHashMap<String,Job> jobs=new LinkedHashMap<>();
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Main main;
    Downloads(Main main){this.main=main;}

    void add(String account,String path,long size){
        String key=Offline.key(account,path);
        if(jobs.containsKey(key))return;
        Job job=new Job(account,path,size);
        jobs.put(key,job);
        job.start();
    }
    void close(){
        for(Job job:new ArrayList<>(jobs.values()))job.remove();
        worker.shutdown();
    }
    final class Job {
        final String account,path,key;
        long done,total;
        String state;
        Runnable render;
        private File partial;
        private final AtomicReference<Remote> active=new AtomicReference<>();
        private final Remote saving=new Remote();
        Job(String account,String path,long size){
            this.account=account;this.path=path;total=size;key=Offline.key(account,path);
        }
        boolean paused(){return active.get()==null;}
        boolean saving(){return active.get()==saving;}
        void draw(){if(render!=null)render.run();}
        void start(){
            Remote client=new Remote();
            if(!active.compareAndSet(null,client))return;
            state="等待下载";draw();
            worker.execute(()->run(client));
        }
        void toggle(){
            Remote client=active.get();
            if(client==null){start();return;}
            if(client==saving||!active.compareAndSet(client,null))return;
            state="已暂停 · 点圆环继续";draw();
            new Thread(client::close,"pause-rsync").start();
        }
        void remove(){
            if(jobs.get(key)!=this)return;
            if(!paused())toggle();
            if(saving())return;
            jobs.remove(key);render=null;
            worker.execute(()->{if(partial!=null)partial.delete();});
        }
        void report(Remote client,String label,long bytes,long size){
            main.runOnUiThread(()->{
                if(active.get()!=client)return;
                state=label;
                if(size>=0){total=size;done=bytes;}
                draw();
            });
        }
        private void run(Remote client){
            if(active.get()!=client)return;
            File file=null;
            boolean raw=true,committing=false;
            try{
                report(client,"正在连接",0,-1);
                ConnectionProfile profile=RsyncBrowser.source(main,account);
                if(profile==null)throw new IOException("请检查连接源");
                client.connect(profile);
                Offline cache=main.offline;
                JSONObject old=cache.get(account,path);
                if(old!=null&&old.optBoolean("pending")&&!old.optBoolean("replace"))throw new IOException("有待上传的修改，请先下拉同步");
                Remote.Stamp stamp=client.stat(path);
                if(stamp==null)throw new IOException("远程文件已删除");
                if(old!=null&&!old.optBoolean("replace")&&cache.file(old).isFile()&&"same".equals(Offline.state(old,stamp))){
                    if(!active.compareAndSet(client,saving))return;
                    committing=true;
                    cache.mark(old,"same");
                }else{
                    if(active.get()!=client)return;
                    File basis=partial!=null?partial:old==null?null:cache.file(old);
                    long retained=partial==null?0:Math.min(partial.length(),stamp.size);
                    report(client,"正在下载",retained,stamp.size);
                    file=File.createTempFile("map-", ".db",cache.dir);
                    client.download(path,file,stamp,n->report(client,n==stamp.size?"正在处理":"正在下载",
                        Math.max(retained,n),stamp.size),basis!=null&&basis.isFile()?basis:null);
                    if(active.get()!=client)return;
                    raw=false;
                    try(Scene scene=Scene.cached(file,main.getCacheDir())){
                        if(!active.compareAndSet(client,saving))return;
                        committing=true;
                        cache.save(account,path,stamp,scene,file,true);
                        file=null;
                    }
                }
                if(partial!=null){partial.delete();partial=null;}
                main.runOnUiThread(()->{
                    jobs.remove(key);render=null;main.downloadFinished();
                });
            }catch(Exception|OutOfMemoryError error){
                String failure=raw?"下载失败 · 点圆环重试":committing?"缓存失败 · 点圆环重试":"画布解析失败 · 点圆环重试";
                Remote expected=committing?saving:client;
                main.runOnUiThread(()->{
                    if(active.compareAndSet(expected,null)){
                        state=failure;draw();
                    }
                });
            }finally{
                client.close();
                if(file!=null){
                    if(raw&&file.length()>(partial==null?0:partial.length())){
                        if(partial!=null)partial.delete();
                        partial=file;
                    }else file.delete();
                }
            }
        }
    }
}
