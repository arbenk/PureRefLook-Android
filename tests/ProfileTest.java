package ink.purview;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

public class ProfileTest {
    public static void main(String[] args)throws Exception{
        KeyGenerator gen=KeyGenerator.getInstance("AES");
        gen.init(256);
        SecretKey key=gen.generateKey();
        ConnectionProfile profile=new ConnectionProfile("example.invalid",41235,"测试用户"," leading & trailing ","参考图");
        String stored=profile.encode(key);
        ConnectionProfile copy=ConnectionProfile.decode(stored,key);
        if(!copy.host.equals(profile.host)||copy.port!=profile.port||!copy.user.equals(profile.user)||
           !copy.password.equals(profile.password)||!copy.module.equals(profile.module))throw new AssertionError();
        if(!copy.id().equals(profile.id())||copy.id().equals(new ConnectionProfile(copy.host,copy.port,copy.user,copy.password,"another").id()))throw new AssertionError();
        System.out.println("Profile roundtrip PASS");
    }
}
