package ink.purview;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;

final class LocalBrowser {
    final Main m;
    final SharedPreferences prefs;
    Uri tree;
    ArrayList<String> trail=new ArrayList<>();
    LocalBrowser(Main host){
        m=host;prefs=m.prefs;
        if(m.resumeLocation()&&prefs.contains("tree")){
            tree=Uri.parse(prefs.getString("tree",""));
            try{
                JSONArray a=new JSONArray(prefs.getString("trail","[]"));
                for(int i=0;i<a.length();i++)trail.add(a.getString(i));
            }catch(Exception ex){trail.clear();}
        }
    }
    void choose(){
        Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if(tree!=null&&!trail.isEmpty())pick.putExtra(DocumentsContract.EXTRA_INITIAL_URI,DocumentsContract.buildDocumentUriUsingTree(tree,trail.get(trail.size()-1)));
        try{m.startActivityForResult(pick,11);}catch(ActivityNotFoundException e){m.alert("系统不支持选择文件夹");}
    }
    void start(Uri chosen){
        if(chosen!=null){tree=chosen;trail.clear();}
        if(tree==null){render(null,"请选择存放画布的文件夹");return;}
        if(trail.isEmpty())trail.add(DocumentsContract.getTreeDocumentId(tree));
        load(new ArrayList<>(trail));
    }
    boolean up(){
        if(trail.size()<2)return false;
        load(new ArrayList<>(trail.subList(0,trail.size()-1)));return true;
    }
    void load(ArrayList<String> target){
        final int task=++m.serial;
        final Uri root=tree;
        boolean filter=prefs.getBoolean("onlyPur",false);
        ProgressBar progress=new ProgressBar(m);
        FrameLayout holder=new FrameLayout(m);holder.addView(progress,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        m.drawer.show(holder);
        m.loading=m.io.submit(()->{
            try{
                Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(root,target.get(target.size()-1));
                ArrayList<LocalEntry> files=new ArrayList<>();
                String[] columns={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE};
                try(Cursor c=m.getContentResolver().query(children,columns,null,null,null)){
                    if(c==null)throw new java.io.IOException();
                    int id=c.getColumnIndexOrThrow(columns[0]),name=c.getColumnIndex(columns[1]),mime=c.getColumnIndex(columns[2]);
                    while(c.moveToNext()){
                        if(task!=m.serial)return;
                        if(c.isNull(id))continue;
                        LocalEntry file=new LocalEntry(c.getString(id),name<0?null:c.getString(name),
                            mime>=0&&Document.MIME_TYPE_DIR.equals(c.getString(mime)));
                        if(!filter||file.folder||file.pur())files.add(file);
                    }
                }
                files.sort(null);
                m.runOnUiThread(()->{
                    if(task!=m.serial||m.drawer==null)return;
                    trail=target;
                    if(m.resumeLocation()){
                        try{
                            try{m.getContentResolver().takePersistableUriPermission(root,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);}
                            catch(SecurityException readOnly){m.getContentResolver().takePersistableUriPermission(root,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
                            String old=prefs.getString("tree",null);
                            prefs.edit().putString("tree",root.toString()).putString("trail",new JSONArray(trail).toString()).apply();
                            if(old!=null&&!old.equals(root.toString()))m.releaseUnused(Uri.parse(old),m.history());
                        }catch(SecurityException ignored){}
                    }
                    render(files,files.isEmpty()?"此目录没有可显示的文件":null);
                });
            }catch(Exception ex){
                m.runOnUiThread(()->{
                    if(task!=m.serial||m.drawer==null)return;
                    if(target.size()>1){load(new ArrayList<>(target.subList(0,target.size()-1)));return;}
                    render(null,"无法访问该目录，请重新选择文件夹");
                });
            }
        });
    }
    void render(ArrayList<LocalEntry> files,String message){
        LinearLayout body=m.column();int pad=m.dp(14);body.setPadding(pad,pad,pad,0);
        LinearLayout tools=new LinearLayout(m);body.addView(tools);
        if(files!=null&&trail.size()>1)button(tools,"↑ 上级",v->up());
        button(tools,tree==null?"选择目录":"更换目录",v->choose());
        button(tools,"选单个文件",v->m.picker());
        m.gap(body,12);
        if(files!=null){
            String path=trail.get(trail.size()-1);
            TextView label=m.text(path,13,0xff687691,false);label.setSingleLine();label.setEllipsize(android.text.TextUtils.TruncateAt.START);
            body.addView(label);m.gap(body,8);
        }
        if(message!=null)body.addView(m.text(message,14,0xff687691,false));
        if(files!=null&&!files.isEmpty()){
            ListView list=new ListView(m);list.setDivider(null);list.setDividerHeight(m.dp(6));
            list.setAdapter(new BaseAdapter(){
                public int getCount(){return files.size();}
                public LocalEntry getItem(int i){return files.get(i);}
                public long getItemId(int i){return i;}
                public View getView(int i,View recycled,ViewGroup parent){
                    TextView row=recycled==null?m.text("",15,0xff192137,true):(TextView)recycled;
                    LocalEntry file=getItem(i);
                    row.setBackground(m.bg(0xffffffff,12));row.setPadding(pad,pad,pad,pad);
                    row.setTextColor(file.folder?0xff4856c9:0xff192137);
                    row.setText(file.folder?"▸   "+file.name:file.name);
                    return row;
                }
            });
            list.setOnItemClickListener((parent,v,i,id)->{
                LocalEntry file=files.get(i);
                if(file.folder){
                    if(trail.contains(file.id))return;
                    ArrayList<String> next=new ArrayList<>(trail);next.add(file.id);load(next);
                }else m.open(DocumentsContract.buildDocumentUriUsingTree(tree,file.id),file.name);
            });
            body.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        }
        m.drawer.show(body);
    }
    void button(LinearLayout row,String label,View.OnClickListener click){
        if(row.getChildCount()>0)row.addView(new Space(m),m.dp(5),1);
        TextView b=m.action(label,0xffffffff,click);b.setTextColor(0xff4856c9);b.setTextSize(14);b.setPadding(0,0,0,0);
        row.addView(b,new LinearLayout.LayoutParams(0,m.dp(46),1));
    }
}
