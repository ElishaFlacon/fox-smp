package fox.updater;

import java.nio.file.*;
import static fox.updater.Installer.*;

/** Run in a separate JVM. Its exit releases the staged installer, just as exiting Minecraft would. */
public class SelfCheck {
    public static void main(String[] args)throws Exception{
        Path root=Path.of("").toRealPath(),jar=root.resolve(SelfUpdate.PATH);
        var old=sha(jar);
        var offer=Updates.check(root,jar,null);
        if(args[0].equals("current")){
            if(offer!=null)throw new AssertionError("Offered a second update");
            return;
        }
        if(offer==null||!offer.self()||offer.pack()!=args[0].equals("both"))throw new AssertionError("Wrong offer");
        Updates.prepare(root,jar,offer);
        Thread.sleep(500);
        if(!sha(jar).equals(old)||!Files.readString(root.resolve(DIR).resolve("status")).equals("pending"))
            throw new AssertionError("Overwrote a running client");
    }
}
