package ink.purview;

import java.io.*;
import java.nio.file.*;
import java.util.*;

public class PackageTest {
    public static void main(String[] args)throws Exception{
        Path temp=Files.createTempFile("pur-test-", ".db");
        try{
            byte[] data=new byte[32768];
            new Random(7).nextBytes(data);
            System.arraycopy("SQLite format 3".getBytes("US-ASCII"),0,data,0,15);
            data[15]=0;data[16]=16;data[17]=0;
            for(int split:new int[]{0,4096,-4096}){
                ByteArrayOutputStream raw=new ByteArrayOutputStream();
                raw.write(new byte[Math.abs(split)]);
                int head=Math.max(split,0);
                raw.write(data,head,data.length-head);raw.write(data,0,head);
                Files.write(temp,raw.toByteArray());
                PurPackage container=new PurPackage();
                try(RandomAccessFile file=new RandomAccessFile(temp.toFile(),"rw")){container.unpack(file);}
                if(!Arrays.equals(data,Files.readAllBytes(temp)))throw new AssertionError("unpack");
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                container.write(temp.toFile(),out);
                if(!Arrays.equals(raw.toByteArray(),out.toByteArray()))throw new AssertionError("round trip");
                byte[] grown=Arrays.copyOf(data,data.length+8192);grown[137]++;
                Files.write(temp,grown);out.reset();container.write(temp.toFile(),out);
                Files.write(temp,out.toByteArray());
                try(RandomAccessFile file=new RandomAccessFile(temp.toFile(),"rw")){new PurPackage().unpack(file);}
                if(!Arrays.equals(grown,Files.readAllBytes(temp)))throw new AssertionError("edited");
            }
            Files.write(temp,new byte[1024]);
            try(RandomAccessFile file=new RandomAccessFile(temp.toFile(),"rw")){
                try{new PurPackage().unpack(file);throw new AssertionError("invalid");}
                catch(IOException expected){}
            }
            System.out.println("Package round trips PASS");
        }finally{Files.deleteIfExists(temp);}
    }
}
