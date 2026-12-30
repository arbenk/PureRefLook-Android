package ink.purview;
import java.util.Arrays;
public class LocalEntryTest {
    public static void main(String[] args){
        String[] names={"公司使用.pur","English.pur","猫 + 100%.PuR","资料.第二版.PUR","画板😀.pur"};
        LocalEntry[] files=new LocalEntry[names.length+1];
        files[0]=new LocalEntry("0","a.jpg");
        for(int i=0;i<names.length;i++){
            String id="primary:中文目录/"+names[i];
            LocalEntry item=new LocalEntry(id,names[i]);
            if(!item.pur()||!names[i].equals(item.name)||!id.equals(item.id)
                ||!names[i].equals(new LocalEntry(id,null).name))throw new AssertionError();
            files[i+1]=item;
        }
        Arrays.sort(files);
        if(!files[names.length].name.equals("a.jpg"))throw new AssertionError();
        LocalEntry dir=new LocalEntry("opaque-id","项目目录",true);
        LocalEntry[] folder={files[0],dir,files[names.length]};
        Arrays.sort(folder);
        if(folder[0]!=dir||!folder[1].pur()||folder[2].pur())throw new AssertionError("folder first");
        System.out.println("Local filenames, directory and file sorting passed");
    }
}
