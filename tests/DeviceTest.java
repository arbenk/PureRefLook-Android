package ink.purview;

import android.graphics.*;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;

public class DeviceTest {
    public static void main(String[] args)throws Exception{
        android.os.Looper.prepareMainLooper();
        java.lang.reflect.Method fonts=Typeface.class.getDeclaredMethod("loadPreinstalledSystemFontMap");
        fonts.setAccessible(true);fonts.invoke(null);
        Scene.Item rich=new Scene.Item();
        Scene.readOldNote(rich,"<!DOCTYPE HTML><html><head><style>p {color:red}</style></head><body style=\"font-size:24px\"><p><span style=\"color:#ff0505;\">第一行 &amp; A</span></p><p>第二行</p></body></html>");
        String plain=rich.note.getText().toString();
        if(!plain.equals("第一行 & A\n第二行")||rich.fg!=0xffff0505||rich.world.mapRadius(1)!=2)throw new AssertionError(plain);
        Scene.Item literal=new Scene.Item();
        Scene.readOldNote(literal,"A < B & C");
        if(!literal.note.getText().toString().equals("A < B & C"))throw new AssertionError();
        File dir=new File("/data/local/tmp");
        File output=File.createTempFile("pur-test-", ".pur",dir);
        try{
            if(args.length==2){
                try(Scene src=Scene.read(System.in,dir,label->{})){
                    System.err.println("Source "+src.images+" images, "+src.notes+" notes");
                    src.writePur(output);
                }
                try(Scene reopened=Scene.cached(output,dir)){
                    if(!reopened.legacy)throw new AssertionError();
                    for(Scene.Item it:reopened.items)if(it.note==null){
                        Bitmap bitmap=reopened.decode(it,64);
                        if(bitmap==null)throw new AssertionError("image "+it.id);
                        bitmap.recycle();
                    }
                    reopened.writePur(new File(args[0]));
                    System.err.println("Roundtrip "+reopened.images+" images, "+reopened.notes+" notes");
                }
                return;
            }
            try(Scene scene=new Scene()){
                scene.path=File.createTempFile("pur-test-", ".db",dir);
                SQLiteDatabase db=scene.db=SQLiteDatabase.openOrCreateDatabase(scene.path,null);
                db.execSQL("create table items(id integer primary key,parent,name,transform,z,opacity,locked,comment)");
                db.execSQL("create table images(id integer primary key,source_type,origin,source,format,checksum,data,width,height)");
                db.execSQL("create table items_images(id integer primary key,image,playback_speed,playback_state,playback_frame,flags,image_transform,image_bounds)");
                db.execSQL("create table items_notes(id integer primary key,text_color,fixed_size,background_color,text,style)");
                db.execSQL("create table items_groups(id)");
                db.execSQL("create table items_drawings(id)");
                db.execSQL("create table metadata(thumbnail)");
                scene.addNote("测试",10,20,200);
                db.close();scene.db=null;
                new File(scene.path+"-journal").delete();
                try(FileInputStream in=new FileInputStream(scene.path);FileOutputStream out=new FileOutputStream(output)){
                    byte[] block=new byte[4096];if(in.read(block)!=4096)throw new IOException();
                    out.write(new byte[4096]);byte[] buf=new byte[8192];int n;
                    while((n=in.read(buf))>0)out.write(buf,0,n);
                    out.write(block);
                }
            }
            try(Scene scene=Scene.cached(output,dir)){
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG,100,bytes);
                Scene.Item image=scene.addImage(bytes.toByteArray(),"sample.png",50,60,200);
                Scene.Item note=scene.addNote("Hello",80,90,120);
                scene.updateNote(note,"中文 test");
                for(Scene.Item item:new Scene.Item[]{image,note}){
                    Matrix matrix=new Matrix(item.transform);
                    matrix.postScale(1.5f,1.5f);matrix.postRotate(90);matrix.postTranslate(25,12);
                    scene.updateTransform(item,matrix);
                }
                scene.writePur(output);
            }
            if(args.length==1)java.nio.file.Files.copy(output.toPath(),new File(args[0]).toPath());
            try(Scene result=Scene.cached(output,dir)){
                if(result.images!=1||result.notes!=2||result.decode(result.items.get(1),1)==null||
                    !result.items.get(2).note.getText().toString().contains("中文 test"))throw new AssertionError();
                for(int i=1;i<=2;i++){
                    float[] axis={1,0};result.items.get(i).transform.mapVectors(axis);
                    if(Math.abs(axis[0])>.001||Math.abs(axis[1]-1.5f)>.001)throw new AssertionError();
                }
                Scene.Item image=result.items.get(1),note=result.items.get(2);
                Matrix before=new Matrix(image.transform),after=new Matrix(before);
                after.postTranslate(120,30);
                result.updateTransform(image,after);
                result.updateNote(note,"改字");
                result.delete(image);
                if(result.images!=0||result.notes!=2)throw new AssertionError("delete count");
                if(result.step(false)!=image||result.items.get(1)!=image)throw new AssertionError("restore order");
                if(result.step(false)!=note||!note.note.getText().toString().contains("中文 test"))throw new AssertionError("restore text");
                result.step(false);
                if(!image.transform.equals(before)||result.dirty()||!result.canRedo())throw new AssertionError("undo transform");
                result.step(true);result.step(true);result.step(true);
                if(!image.transform.equals(after)||result.images!=0||result.canRedo())throw new AssertionError("redo");
                result.step(false);
                Scene.Item added=result.addNote("new",1,2,120,4);
                if(result.canRedo())throw new AssertionError("stale redo");
                result.step(false);
                if(result.items.contains(added)||result.notes!=2)throw new AssertionError("undo add");
                result.step(true);
                if(!result.items.contains(added)||added.world.mapRadius(1)!=4)throw new AssertionError("redo add");
                result.delete(added);result.delete(note);result.delete(image);
                File test=File.createTempFile("delete-test-", ".pur",dir);
                try{
                    result.writePur(test);
                    try(Scene saved=Scene.cached(test,dir)){
                        if(saved.items.size()!=1||saved.images!=0||saved.notes!=1)throw new AssertionError("delete save");
                    }
                    result.delete(result.items.get(0));result.writePur(test);
                    try(Scene saved=Scene.cached(test,dir)){
                        if(!saved.items.isEmpty())throw new AssertionError("empty save");
                    }
                    result.step(false);result.step(false);result.writePur(test);
                    try(Scene saved=Scene.cached(test,dir)){
                        if(saved.images!=1||saved.decode(saved.items.get(1),1)==null)throw new AssertionError("image restored");
                    }
                    result.markSaved();
                    if(result.dirty()||result.canRedo())throw new AssertionError("saved history");
                }finally{test.delete();}
                System.out.println("Android SQLite, PNG, notes, transform, delete, undo/redo and save PASS");
            }
        }finally{output.delete();}
    }
}
