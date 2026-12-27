package fox.updater;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;
import java.util.zip.ZipFile;
import static fox.updater.Installer.*;

/** Separate from pack paths. Only an authenticated release may replace this one file. */
record SelfUpdate(String version,long length,String hash) {
    static final String JAR="FOX-Updater.jar", PATH="mods/"+JAR;
    static final int MAX_BYTES=8*1024*1024;
    static boolean isSelf(Entry e){return PATH.equals(e.name());}

    static SelfUpdate parse(String version,String size,String hash)throws IOException{
        number(version);
        long length=Long.parseLong(size);
        ensure(length>0&&length<=MAX_BYTES&&hash.matches("[a-f0-9]{64}"),"Bad updater descriptor");
        return new SelfUpdate(version,length,hash);
    }
    static long number(String version)throws IOException{
        ensure(version.matches("(?:0|[1-9][0-9]{0,4})(?:\\.(?:0|[1-9][0-9]{0,4})){2}\\+26\\.4"),"Bad updater version");
        long n=0;
        for(String part:version.substring(0,version.indexOf('+')).split("\\."))
            n=100000*n+Long.parseLong(part);
        return n;
    }
    private static byte[] read(ZipFile zip,String name,int max)throws IOException{
        var entry=zip.getEntry(name);
        ensure(entry!=null&&entry.getSize()>0&&entry.getSize()<=max,"Missing updater metadata");
        try(var in=zip.getInputStream(entry)){
            var data=in.readNBytes(max+1);
            ensure(data.length==entry.getSize(),"Invalid updater metadata");
            return data;
        }
    }
    static String installedVersion(Path file)throws IOException{
        ensure(Files.isRegularFile(file)&&Files.size(file)<=MAX_BYTES,"Not an updater");
        try(var jar=new ZipFile(file.toFile());var key=Installer.class.getResourceAsStream("/fox-release.pub")){
            ensure(key!=null&&Arrays.equals(read(jar,"fox-release.pub",1024),key.readAllBytes()),"Different release key");
            ensure(jar.getEntry("fox/updater/Installer.class")!=null&&jar.getEntry("fox/updater/FoxUpdater.class")!=null,
                    "Missing updater classes");
            String v=new String(read(jar,"fox-updater.version",64),StandardCharsets.US_ASCII);
            number(v);
            return v;
        }
    }
    void verify(Path file)throws Exception{
        ensure(Files.size(file)==length&&sha(file).equals(hash),"Updater hash mismatch");
        ensure(installedVersion(file).equals(version),"Updater version mismatch");
    }
    Entry plan(Path root)throws Exception{
        Path current=checked(root,PATH);
        if(!Files.isRegularFile(current))throw new Conflict(PATH);
        long installed=number(installedVersion(current));
        String old=sha(current);
        if(old.equals(hash)){
            ensure(Files.size(current)==length&&number(version)==installed,"Mismatched installed updater");
            return null;
        }
        if(number(version)<=installed)throw new Conflict(PATH);
        return new Entry(true,PATH,length,hash,old);
    }
}
