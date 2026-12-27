package fox.updater;
import java.nio.file.*;
import java.util.*;
import static fox.updater.Installer.*;

public class Check {
    interface Task {void run() throws Exception;}
    static void rejects(Task task) throws Exception {
        try{task.run();}catch(Exception good){return;}
        throw new AssertionError("Should have been rejected");
    }
    static void require(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        for(String bad:List.of("../abc","mods/../outside.jar","mods/CON.jar","config/../../server.properties",
            "config/D:/a.json","saves/world.dat","mods/FOX-Updater.jar","config/auto.exe","mods/a/b.jar","config/a\\b.cfg")){
            rejects(()->validateName(bad));
        }
        byte[] manifest=Files.readAllBytes(Path.of("build",INDEX));
        manifest[18]^=2;
        rejects(()->parse(manifest));
        manifest[18]^=2;
        manifest[112]^=1;
        rejects(()->parse(manifest));
        Path temp=Files.createTempDirectory("fox-test-").toRealPath();
        try{
            Path game=temp.resolve("game"),data=game.resolve(DIR),job=temp.resolve("job");
            Files.createDirectories(data);Files.createDirectories(job);
            Files.copy(Path.of("build",INDEX),job.resolve(INDEX));
            Files.writeString(job.resolve(ZIP),"bad");
            rejects(()->apply(game,job));
            Files.copy(Path.of("build",ZIP),job.resolve(ZIP),StandardCopyOption.REPLACE_EXISTING);
            Release r=parse(Files.readAllBytes(job.resolve(INDEX)));
            Path user=game.resolve("options.txt");
            Files.writeString(user,"custom settings");
            Entry target=r.files().stream().filter(Entry::put).findFirst().orElseThrow();
            Path dest=game.resolve(target.name());
            Files.createDirectories(dest.getParent());Files.writeString(dest,"keep");
            rejects(()->apply(game,job));
            require(Files.readString(dest).equals("keep"));
            Files.delete(dest);
            apply(game,job);require(plan(game,r).isEmpty());apply(game,job);
            require(sha(dest).equals(target.hash())&&Files.readString(user).equals("custom settings"));
            Files.writeString(data.resolve("revision"),"9999999");
            rejects(()->plan(game,r));
            System.out.println("PASS paths, signature, archive, conflict, preservation, idempotency, downgrade");
        }finally{removeTemp(temp);}
    }
}
