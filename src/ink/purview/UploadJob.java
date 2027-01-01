package ink.purview;

import android.app.job.*;
import android.content.*;
import org.json.JSONObject;

public final class UploadJob extends JobService {
    private static final int ID=731;
    private volatile Remote active;
    private volatile JobParameters current;
    static void schedule(Context context){
        JobScheduler scheduler=context.getSystemService(JobScheduler.class);
        scheduler.schedule(new JobInfo.Builder(ID,new ComponentName(context,UploadJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
            .setBackoffCriteria(30000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build());
    }
    public boolean onStartJob(JobParameters params){
        current=params;
        new Thread(()->{
            Offline cache=Offline.instance(this);
            boolean retry=false;
            for(JSONObject item:cache.entries()){
                if(!item.optBoolean("queued"))continue;
                try(Remote remote=new Remote()){
                    active=remote;
                    if(current!=params)return;
                    cache.push(this,item,remote);
                }catch(Exception error){retry=true;}
            }
            if(current==params)jobFinished(params,retry);
        },"pur-upload").start();
        return true;
    }
    public boolean onStopJob(JobParameters params){
        current=null;
        Remote remote=active;if(remote!=null)remote.close();
        return true;
    }
}
