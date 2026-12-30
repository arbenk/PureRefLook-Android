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
    Offline(Context context){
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
        item.put("state",state);
        store.edit().putString(id,item.toString()).apply();
    }
    synchronized void save(String account,String path,Remote.Stamp stamp,Scene scene,boolean updating)throws Exception{
        JSONObject old=get(account,path);
        String id=key(account,path);
        JSONObject item=new JSONObject().put("uri",id).put("account",account).put("path",path)
            .put("name",path.substring(path.lastIndexOf('/')+1)).put("db",scene.path.getName())
            .put("saved",updating&&old!=null?old.optLong("saved"):System.currentTimeMillis()).put("size",stamp.size).put("time",stamp.time)
            .put("state",stamp.time<0?"unknown":"same")
            .put("desc",String.format(Locale.ROOT,"%s · %.1f MB",account.substring(account.lastIndexOf(47)+1),stamp.size/1048576d));
        if(!store.edit().putString(id,item.toString()).commit()){
            SharedPreferences.Editor rollback=store.edit();
            if(old==null)rollback.remove(id);else rollback.putString(id,old.toString());
            rollback.apply();
            throw new IOException("无法保存缓存，请检查剩余空间");
        }
        scene.keep=true;
        if(old!=null){file(old).delete();cover(old).delete();}
        if(scene.cover!=null)try(FileOutputStream out=new FileOutputStream(cover(item))){
            scene.cover.compress(Bitmap.CompressFormat.PNG,100,out);
        }catch(IOException ignored){}
    }
    synchronized boolean remove(JSONObject item){
        File f=file(item);
        if(f.exists()&&!f.delete())return false;
        cover(item).delete();
        store.edit().remove(item.optString("uri")).apply();
        return true;
    }
}
