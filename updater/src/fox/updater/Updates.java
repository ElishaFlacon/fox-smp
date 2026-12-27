package fox.updater;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import static fox.updater.Installer.*;

/** The only network source is the public client release feed. */
final class Updates {
    private static final String RELEASES="https://github.com/ElishaFlacon/fox-smp/releases/";
    record Offer(Release release,byte[] manifest) {}

    static void fetch(String asset,OutputStream output,long limit)throws IOException{
        URI uri=URI.create(RELEASES+asset);
        for(int redirect=0;redirect<5;redirect++){
            String host=uri.getHost();
            ensure("https".equals(uri.getScheme())&&host!=null&&uri.getUserInfo()==null&&
                (host.equals("github.com")||host.endsWith(".githubusercontent.com")),"Unexpected release host");
            var connection=(HttpURLConnection)uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(10000);connection.setReadTimeout(25000);
            connection.setRequestProperty("User-Agent","FOX-Updater/1.0");
            connection.setRequestProperty("Cache-Control","no-cache");
            try{
                int code=connection.getResponseCode();
                if(Set.of(301,302,303,307,308).contains(code)){
                    uri=uri.resolve(connection.getHeaderField("Location"));continue;
                }
                ensure(code==200,"HTTP "+code);
                ensure(connection.getContentLengthLong()<=limit,"Size limit");
                try(var in=connection.getInputStream()){
                    byte[] buf=new byte[65536];long bytes=0;
                    for(int len;(len=in.read(buf))!=-1;){
                        ensure((bytes+=len)<=limit,"Size limit");output.write(buf,0,len);
                    }
                }
                return;
            }finally{connection.disconnect();}
        }
        throw new IOException("Too many redirects");
    }
    static Offer check(Path root,Path installedPoe)throws Exception{
        var buf=new ByteArrayOutputStream();
        fetch("latest/download/"+INDEX,buf,INDEX_LIMIT);
        var bytes=buf.toByteArray();
        var rel=parse(bytes);
        var changes=plan(root,rel);
        if(changes.isEmpty())return null;
        // A renamed mod must not end up being loaded twice.
        if(installedPoe!=null&&rel.files().stream().anyMatch(e->e.put()&&e.name().startsWith("mods/FOX-PoE-Client-"))
            &&rel.files().stream().noneMatch(e->root.resolve(e.name()).equals(installedPoe)))
            throw new Conflict(installedPoe.getFileName().toString());
        return new Offer(rel,bytes);
    }
    static void prepare(Path root,Path updater,Offer offer)throws Exception{
        Path home=checked(root,DIR);
        Files.createDirectories(home);
        ensure(!Files.exists(checked(home,"incomplete")),"Previous install interrupted");
        Path job=Files.createTempDirectory(home,"job-");
        try{
            Files.write(job.resolve(INDEX),offer.manifest());
            try(var out=Files.newOutputStream(job.resolve(ZIP))){
                fetch("download/"+offer.release().tag()+"/"+ZIP,out,offer.release().length());
            }
            verify(job);
            ensure(!plan(root,offer.release()).isEmpty(),"Already updated");
            String jvm=System.getProperty("os.name").startsWith("Windows")?"javaw.exe":"java";
            var executable=Path.of(System.getProperty("java.home"),"bin",jvm);
            var pb=new ProcessBuilder(executable.toString(),"-cp",updater.toString(),Installer.class.getName(),
                "install",job.getFileName().toString(),Long.toString(ProcessHandle.current().pid()));
            pb.directory(root.toFile()).redirectErrorStream(true)
              .redirectOutput(ProcessBuilder.Redirect.appendTo(checked(home,"install.log").toFile()));
            replace(checked(home,"status"),"pending".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var process=pb.start();
            if(process.waitFor(450,java.util.concurrent.TimeUnit.MILLISECONDS))throw new IOException("Installer ended early");
        }catch(Exception e){
            removeTemp(job);throw e;
        }
    }
}
