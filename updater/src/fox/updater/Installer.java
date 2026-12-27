package fox.updater;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import java.util.zip.ZipInputStream;
import static java.nio.file.StandardCopyOption.*;
import static java.nio.file.StandardOpenOption.*;

/** JDK only. Also runs outside Minecraft, once the launcher has released the JARs. */
public final class Installer {
    static final String DIR=".fox-updater", INDEX="fox-update-v2.txt", ZIP="FOX-Client.zip";
    static final int INDEX_LIMIT=256*1024;
    static final long LIMIT=1024L*1024*1024;
    record Entry(boolean put,String name,long length,String hash,String previous) {}
    record Release(int revision,long length,String hash,String title,List<Entry> files,SelfUpdate updater) {
        String tag(){return "26.4-r"+revision;}
    }
    static void ensure(boolean ok,String msg) throws IOException {
        if(!ok)throw new IOException(msg);
    }
    static void validateName(String path) throws IOException {
        String[] parts=path.split("/",-1);
        ensure(parts.length>=2&&path.length()<=215,"Invalid path");
        for(String part:parts){
            ensure(part.matches("[\\p{L}\\p{N}_!+@-][\\p{L}\\p{N} _!.+@()=-]{0,135}")&&!part.endsWith(".")&&!part.endsWith(" "),"Bad path component");
            ensure(!part.matches("(?i)(con|aux|nul|prn|com[0-9]|lpt[0-9])(\\..*)?"),"Device");
        }
        ensure(switch(parts[0]){
            case "mods" -> parts.length==2&&path.endsWith(".jar")&&!path.toLowerCase(Locale.ROOT).startsWith("mods/fox-updater");
            case "config" -> path.matches(".*\\.(properties|json|json5|yml|yaml|cfg|toml|conf|txt|xml)");
            case "resourcepacks","shaderpacks" -> parts.length==2&&path.endsWith(".zip");
            default -> false;
        },"Not managed: "+path);
    }
    static Path checked(Path base,String name)throws IOException{
        Path p=base;
        for(String part:name.split("/")){
            p=p.resolve(part);
            ensure(!Files.isSymbolicLink(p),"Symbolic link");
            if(Files.exists(p,LinkOption.NOFOLLOW_LINKS)){
                var attrs=Files.readAttributes(p,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                ensure(!attrs.isOther()&&p.toRealPath().equals(p),"Non-local path");
            }
        }
        ensure(p.normalize().startsWith(base),"Outside pack");
        return p;
    }
    static Release parse(byte[] signed)throws Exception{
        ensure(signed.length<=INDEX_LIMIT,"Large manifest");
        String text=new String(signed,StandardCharsets.UTF_8);
        int start=text.indexOf('\n');
        ensure(start==88&&text.endsWith("\n"),"Bad signature line");
        var sig=Signature.getInstance("Ed25519");
        try(var in=Installer.class.getResourceAsStream("/fox-release.pub")){
            var encoded=Base64.getDecoder().decode(new String(in.readAllBytes(),StandardCharsets.US_ASCII).trim());
            sig.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(encoded)));
        }
        sig.update(signed,start+1,signed.length-start-1);
        ensure(sig.verify(Base64.getDecoder().decode(text.substring(0,start))),"Invalid release signature");
        String[] lines=text.substring(start+1).split("\n"),h=lines[0].split("\t",-1);
        ensure(h.length==9&&"FOX2".equals(h[0])&&"26.4".equals(h[1])&&lines.length>1&&lines.length<=1025,"Wrong manifest");
        int rev=Integer.parseInt(h[2]);
        long bytes=Long.parseLong(h[3]),total=0;
        ensure(rev>0&&bytes>0&&bytes<=LIMIT&&h[4].matches("[a-f0-9]{64}")&&h[5].length()<=60,"Bad release");
        var seen=new HashSet<String>();
        var files=new ArrayList<Entry>();
        for(int i=1;i<lines.length;i++){
            String[] f=lines[i].split("\t",-1);
            ensure(f.length==5&&(f[0].equals("+")||f[0].equals("-")),"Bad row");
            validateName(f[1]);
            ensure(seen.add(f[1].toLowerCase(Locale.ROOT)),"Duplicate");
            long len=Long.parseLong(f[2]);
            ensure(len>=0&&len<=LIMIT&&(total+=len)<=LIMIT&&f[3].matches("[a-f0-9]{64}")&&f[4].matches("-|[a-f0-9]{64}(,[a-f0-9]{64})*"),"Bad file");
            files.add(new Entry(f[0].equals("+"),f[1],len,f[3],f[4]));
        }
        return new Release(rev,bytes,h[4],h[5],List.copyOf(files),SelfUpdate.parse(h[6],h[7],h[8]));
    }
    static String sha(Path p)throws Exception{
        var hash=MessageDigest.getInstance("SHA-256");
        try(var in=new DigestInputStream(Files.newInputStream(p),hash)){in.transferTo(OutputStream.nullOutputStream());}
        return HexFormat.of().formatHex(hash.digest());
    }
    static class Conflict extends IOException{Conflict(String path){super(path);}}
    static List<Entry> plan(Path root,Release rel)throws Exception{
        var changes=new ArrayList<Entry>();
        var home=checked(root,DIR);
        Path marker=checked(home,"revision");
        if(Files.exists(marker))ensure(Integer.parseInt(Files.readString(marker).strip())<=rel.revision,"Older release");
        for(Entry e:rel.files){
            Path p=checked(root,e.name);
            if(!Files.exists(p)){if(e.put)changes.add(e);continue;}
            if(!Files.isRegularFile(p)||Files.size(p)>LIMIT)throw new Conflict(e.name);
            String current=sha(p);
            if(e.hash.equals(current)){if(!e.put)changes.add(e);continue;}
            if(!e.put||!Arrays.asList(e.previous.split(",")).contains(current))throw new Conflict(e.name);
            changes.add(e);
        }
        // The updater is a single fixed destination, never a path from the archive.
        var self=rel.updater.plan(root);
        if(self!=null)changes.add(self);
        return changes;
    }
    static void replace(Path dest,byte[] content)throws IOException{
        Path t=Files.createTempFile(dest.getParent(),"fox-", ".part");
        try{Files.write(t,content);Files.move(t,dest,ATOMIC_MOVE,REPLACE_EXISTING);}
        finally{Files.deleteIfExists(t);}
    }
    static void verifyZip(Release r,Path zip,Path stage)throws Exception{
        ensure(Files.size(zip)==r.length&&sha(zip).equals(r.hash),"Bad zip");
        Map<String,Entry> expected=new HashMap<>();
        for(Entry e:r.files)if(e.put)expected.put(e.name,e);
        try(var in=new ZipInputStream(new BufferedInputStream(Files.newInputStream(zip)))){
            for(var ze=in.getNextEntry();ze!=null;ze=in.getNextEntry()){
                Entry e=expected.remove(ze.getName());
                ensure(e!=null&&!ze.isDirectory(),"Unexpected ZIP entry");
                Path p=checked(stage,e.name);
                Files.createDirectories(p.getParent());
                try(var f=Files.newOutputStream(p,CREATE_NEW)){
                    byte[] buf=new byte[65536];
                    long count=0;
                    for(int len;(len=in.read(buf))!=-1;){ensure((count+=len)<=e.length,"Overlong entry");f.write(buf,0,len);}
                    ensure(count==e.length,"Truncated entry");
                }
                ensure(sha(p).equals(e.hash),"Bad file digest");
            }
        }
        ensure(expected.isEmpty(),"Missing entries");
    }
    static void removeTemp(Path stage)throws IOException{
        try(var walk=Files.walk(stage)){
            for(Path p:walk.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);
        }
    }
    static void verify(Path dir)throws Exception{
        Path temp=Files.createTempDirectory("fox-check-").toRealPath();
        try{
            Release r=parse(Files.readAllBytes(dir.resolve(INDEX)));
            verifyZip(r,dir.resolve(ZIP),temp);
            r.updater.verify(dir.resolve(SelfUpdate.JAR));
        }
        finally{removeTemp(temp);}
    }
    static void stage(Release r,Path job,Path staging,List<Entry> changes)throws Exception{
        if(changes.stream().anyMatch(e->!SelfUpdate.isSelf(e)))
            verifyZip(r,checked(job,ZIP),staging);
        if(changes.stream().anyMatch(SelfUpdate::isSelf)){
            Path file=staging.resolve(SelfUpdate.PATH);
            Files.createDirectories(file.getParent());
            Path source=checked(job,SelfUpdate.JAR);
            ensure(Files.size(source)==r.updater.length(),"Wrong updater size");
            Files.copy(source,file);
            r.updater.verify(file);
        }
    }
    static void apply(Path root,Path job)throws Exception{
        Path home=checked(root,DIR);
        Path pending=checked(home,"incomplete");
        ensure(!Files.exists(pending),"Restore the previous backup first");
        Release r=parse(Files.readAllBytes(checked(job,INDEX)));
        Path staging=Files.createTempDirectory(home,"stage-");
        try{
            var changes=plan(root,r);
            if(changes.isEmpty())return;
            stage(r,job,staging,changes);
            Path dir=checked(home,"backups");
            Files.createDirectories(dir);
            Path backup=Files.createTempDirectory(dir,r.tag()+"-");
            var moves=new ArrayList<Entry>();
            var saved=new LinkedHashMap<Entry,String>();
            for(Entry e:changes){
                Path live=checked(root,e.name);
                if(Files.exists(live)){
                    Path copy=backup.resolve(e.name);
                    Files.createDirectories(copy.getParent());
                    Files.copy(live,copy);
                    String old=sha(copy);
                    ensure(e.put?Arrays.asList(e.previous.split(",")).contains(old):old.equals(e.hash),"File changed");
                    saved.put(e,old);
                }else{ensure(e.put,"Source missing");saved.put(e,"-");}
            }
            StringBuilder rollback=new StringBuilder();
            saved.forEach((e,hash)->rollback.append(hash).append("  ").append(e.name).append('\n'));
            Files.writeString(backup.resolve("restore.txt"),rollback,CREATE_NEW);
            Files.writeString(pending,backup.getFileName().toString(),CREATE_NEW);
            try{
                // Retire old versions first. On Windows a locked JAR fails before any replacement is installed.
                for(boolean put:new boolean[]{false,true})for(Entry e:changes)if(e.put==put){
                    Path live=checked(root,e.name);
                    String old=saved.get(e);
                    ensure(old.equals("-")?!Files.exists(live):Files.exists(live)&&sha(live).equals(old),"Changed during install");
                    if(put){
                        Files.createDirectories(live.getParent());
                        if(old.equals("-"))Files.move(staging.resolve(e.name),live);
                        else Files.move(staging.resolve(e.name),live,ATOMIC_MOVE,REPLACE_EXISTING);
                    }else Files.delete(live);
                    moves.add(e);
                }
                ensure(plan(root,r).isEmpty(),"Post-install mismatch");
                replace(checked(home,"revision"),Integer.toString(r.revision).getBytes(StandardCharsets.UTF_8));
            }catch(Exception failure){
                for(Entry e:moves.reversed()){
                    Path dest=checked(root,e.name);
                    if(e.put)ensure(sha(dest).equals(e.hash),"Changed during rollback");
                    if(saved.get(e).equals("-"))Files.delete(dest);
                    else Files.copy(backup.resolve(e.name),dest,REPLACE_EXISTING);
                }
                Files.delete(pending);
                throw failure;
            }
            Files.delete(pending);
        }finally{removeTemp(staging);}
    }
    public static void main(String[] args)throws Exception{
        if(args.length==2&&"verify".equals(args[0])){verify(Path.of(args[1]));return;}
        ensure(args.length==3&&"install".equals(args[0])&&args[1].matches("job-[0-9]+"),"Bad request");
        Path root=Path.of("").toRealPath(),home=checked(root,DIR),job=checked(home,args[1]);
        long pid=Long.parseLong(args[2]);
        var parent=ProcessHandle.current().parent();
        ensure(parent.isPresent()&&parent.get().pid()==pid,"Unexpected parent process");
        parent.get().onExit().join();
        try(var channel=FileChannel.open(checked(home,"lock"),CREATE,WRITE);var lock=channel.tryLock()){
            if(lock==null)return;
            Path status=checked(home,"status");
            try{
                var runner=Path.of(Installer.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
                ensure(sha(runner).equals(sha(checked(root,SelfUpdate.PATH))),"Updater changed while waiting");
                apply(root,job);
                replace(status,"done".getBytes(StandardCharsets.UTF_8));
                removeTemp(job);
            }catch(Exception e){
                replace(status,"error".getBytes(StandardCharsets.UTF_8));throw e;
            }
        }
    }
}
