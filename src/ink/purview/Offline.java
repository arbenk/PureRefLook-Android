package ink.purview;

import android.content.*;
import android.graphics.Bitmap;
import org.json.*;
import java.io.*;
import java.util.*;

final class Offline {
    private static boolean initialized;
    final SharedPreferences store;
    final File dir;
    private static Offline shared;
    static synchronized Offline instance(Context context){
        if(shared==null)shared=new Offline(context.getApplicationContext());
        return shared;
    }
    private Offline(Context context){
        store=context.getSharedPreferences("offline",Context.MODE_PRIVATE);
        dir=new File(context.getFilesDir(),"maps");
        dir.mkdirs();
        // A process killed mid-transfer may leave an uncommitted staging file.
        synchronized(Offline.class){
            if(!initialized){
                HashSet<String> live=new HashSet<>();
                for(JSONObject entry:entries())live.add(entry.optString("db"));
                File[] maps=dir.listFiles();
                if(maps!=null&&live.size()==store.getAll().size())for(File f:maps){
                    String name=f.getName();
                    if(name.startsWith("map-")&&name.endsWith(".db")&&!live.contains(name)){
                        f.delete();new File(dir,name+".png").delete();
                    }
                }
                initialized=true;
            }
        }
    }
    static String account(ConnectionProfile p){
        return p.id();
    }
    static String key(String account,String path){return account+"\n"+path;}
    File file(JSONObject item){return new File(dir,item.optString("db"));}
    File cover(JSONObject item){return new File(dir,item.optString("db")+".png");}
    JSONObject get(String account,String path){
        try{return new JSONObject(store.getString(key(account,path),""));}
        catch(JSONException e){return null;}
    }
    ArrayList<JSONObject> entries(){
        ArrayList<JSONObject> result=new ArrayList<>();
        for(Object data:store.getAll().values())try{result.add(new JSONObject((String)data));}catch(Exception ignored){}
        result.sort((a,b)->Long.compare(b.optLong("saved"),a.optLong("saved")));
        return result;
    }
    static String state(JSONObject item,Remote.Stamp stamp){
        return Remote.compare(stamp,item.optLong("size"),item.optLong("time",-1));
    }
    synchronized void mark(JSONObject item,String state)throws JSONException{
        String id=item.getString("uri");
        JSONObject latest=new JSONObject(store.getString(id,"{}"));
        if(!item.getString("db").equals(latest.optString("db")))return;
        if(latest.optBoolean("pending"))return;
        item.put("state",state);
        store.edit().putString(id,item.toString()).apply();
    }
    synchronized void save(String account,String path,Remote.Stamp stamp,Scene scene,File raw,boolean updating)throws Exception{
        JSONObject old=get(account,path);
        if(old!=null&&old.optBoolean("pending")&&!old.optBoolean("replace"))throw new IOException("本地修改尚未上传");
        String id=key(account,path);
        JSONObject item=new JSONObject().put("uri",id).put("account",account).put("path",path)
            .put("name",path.substring(path.lastIndexOf('/')+1)).put("db",raw.getName())
            .put("wrapped",true).put("hash",hash(raw)).put("saved",updating&&old!=null?old.optLong("saved"):System.currentTimeMillis()).put("size",stamp.size).put("time",stamp.time)
            .put("state",stamp.time<0?"unknown":"same")
            .put("desc",String.format(Locale.ROOT,"%s · %.1f MB",account.substring(account.lastIndexOf(47)+1),stamp.size/1048576d));
        if(!store.edit().putString(id,item.toString()).commit()){
            SharedPreferences.Editor rollback=store.edit();
            if(old==null)rollback.remove(id);else rollback.putString(id,old.toString());
            rollback.apply();
            throw new IOException("无法保存缓存，请检查剩余空间");
        }

        if(old!=null){file(old).delete();cover(old).delete();}
        scene.saveCover(cover(item),false);
    }
    static String hash(File file)throws Exception{
        java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
        try(InputStream input=new FileInputStream(file)){
            byte[] buffer=new byte[131072];int n;
            while((n=input.read(buffer))!=-1)digest.update(buffer,0,n);
        }
        return Base64.getEncoder().encodeToString(digest.digest());
    }
    private void commit(JSONObject item)throws Exception{
        String key=item.getString("uri"),previous=store.getString(key,null);
        if(!store.edit().putString(key,item.toString()).commit()){
            store.edit().putString(key,previous).apply();
            throw new IOException("无法保存同步状态");
        }
    }
    synchronized void saveEdit(JSONObject entry,Scene scene)throws Exception{
        JSONObject item=get(entry.getString("account"),entry.getString("path"));
        if(item==null||!entry.getString("db").equals(item.getString("db")))throw new IOException("缓存已变化");
        File old=file(item),next=File.createTempFile("map-", ".db",dir);
        boolean done=false;
        try{
            scene.writePur(next);
            File cover=cover(item);
            item.put("db",next.getName()).put("pending",true).put("state","pending")
                .put("replace",false).put("queued",false).put("uploaded",false);
            commit(item);done=true;
            entry.put("db",next.getName());old.delete();cover.delete();scene.markSaved();
            scene.saveCover(cover(item),true);
        }finally{if(!done)next.delete();}
    }
    synchronized boolean resolve(JSONObject entry,boolean local)throws Exception{
        JSONObject item=get(entry.getString("account"),entry.getString("path"));
        if(item==null||!entry.getString("db").equals(item.getString("db"))||!"conflict".equals(item.optString("state")))return false;
        if(local){
            item.put("time",item.getLong("remoteTime")).put("size",item.getLong("remoteSize"))
                .put("hash",item.optString("remoteHash")).put("state","pending").put("force",true);
        }else item.put("replace",true).put("queued",false);
        commit(item);return true;
    }
    interface Progress {void update(String key,int percent);}
    volatile Progress listener;
    final java.util.concurrent.ConcurrentMap<String,Integer> uploading=new java.util.concurrent.ConcurrentHashMap<>();
    private void report(String key,int value){
        Integer previous=value<0?uploading.remove(key):uploading.put(key,value);
        Progress callback=listener;
        if(callback!=null&&(previous==null||previous!=value))callback.update(key,value);
    }
    // Serialize writes with cache replacement. UI reads the last committed snapshot.
    synchronized void push(Context context,JSONObject entry,Remote client)throws Exception{
        String account=entry.getString("account"),path=entry.getString("path");
        JSONObject item=get(account,path);
        if(item==null||!item.optBoolean("pending")||item.optBoolean("replace")||
            "conflict".equals(item.optString("state"))||!entry.getString("db").equals(item.getString("db")))return;
        String key=item.getString("uri");
        report(key,0);
        try{
            send(context,client,item,account,path,key);
            if(item.optBoolean("uploaded"))report(key,100);
        }finally{report(key,-1);}
    }
    private void send(Context context,Remote client,JSONObject item,String account,String path,String key)throws Exception{
        commit(item.put("queued",true));
        ConnectionProfile profile=RsyncBrowser.source(context,account);
        if(profile==null)throw new IOException("请检查连接源");
        client.connect(profile);
        Remote.Stamp stamp=client.stat(path);
        File local=file(item);
        long before=stamp==null?1:Math.max(1,stamp.size),length=Math.max(1,local.length());
        String current=stamp==null?"":client.hash(path,stamp,local,n->report(key,(int)(n*20/before)));
        report(key,20);
        String edited=hash(local);
        boolean matches=stamp==null?item.optBoolean("force")&&item.optLong("time")==-1:
            item.has("hash")?current.equals(item.optString("hash")):"same".equals(state(item,stamp));
        if(!current.equals(edited)){
            if(!matches){
                commit(item.put("state","conflict").put("queued",false).put("remoteHash",current)
                    .put("remoteTime",stamp==null?-1:stamp.time).put("remoteSize",stamp==null?0:stamp.size));
                return;
            }
            Remote.Stamp latest=client.stat(path);
            if(stamp==null?latest!=null:latest==null||!stamp.matches(latest.size,latest.time))
                throw new IOException("服务器文件已变化，请重试");
            client.upload(path,local,n->report(key,20+(int)(n*65/length)));stamp=client.stat(path);
            if(stamp==null||stamp.size!=local.length()||!edited.equals(client.hash(path,stamp,local,n->report(key,85+(int)(n*14/length)))))
                throw new IOException("上传校验失败");
        }
        commit(item.put("pending",false).put("queued",false).put("uploaded",true).put("state","same")
            .put("force",false).put("hash",edited).put("time",stamp.time).put("size",stamp.size));
    }
    synchronized boolean remove(JSONObject item){
        JSONObject latest=get(item.optString("account"),item.optString("path"));
        if(latest==null||latest.optBoolean("pending")||!item.optString("db").equals(latest.optString("db")))return false;
        File f=file(item);
        if(f.exists()&&!f.delete())return false;
        cover(item).delete();
        store.edit().remove(item.optString("uri")).apply();
        return true;
    }
}
