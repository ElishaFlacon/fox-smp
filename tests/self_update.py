"""Exercise two local test versions with an ephemeral signing key, including a real post-exit swap."""
import json, os, shutil, subprocess, sys, tempfile, time
from pathlib import Path

repo=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(repo/'tools'))
import release

def fixtures(path):
    release.src=shutil.copytree(repo/'updater',path/'src')
    release.out=path/'build'
    release.out.mkdir()
    release.pubfile=release.src/'fox-release.pub'
    key=release.Ed25519PrivateKey.generate()
    s=release.serialization
    release.pubfile.write_bytes(release.base64.b64encode(key.public_key().public_bytes(s.Encoding.DER,s.PublicFormat.SubjectPublicKeyInfo))+b'\n')
    release.signing_key=lambda:key
    # Route only the test build's network transport to files in the sandbox.
    code=release.src/'src/fox/updater/Updates.java'
    text=code.read_text('utf8')
    code.write_text(text[:text.index('        URI uri=')]+
        '''        Files.copy(Path.of(System.getProperty("fixture"),asset.substring(asset.lastIndexOf('/')+1)),output);
    }
'''+text[text.index('    static Offer check'):],encoding='utf8')
    meta=release.src/'fabric.mod.json'
    data=json.loads(meta.read_text('utf8'))
    for version in ('1.1.0','1.1.1'):
        data['version']=version+'+26.4'
        meta.write_text(json.dumps(data),encoding='utf8')
        release.build()
        if version=='1.1.0':shutil.copyfile(release.out/'FOX-Updater.jar',path/'before.jar')
    release.pack()
    return release.out

def test(path):
    bundle=fixtures(path)
    subprocess.run(['javac','--release','25','-cp',str(path/'before.jar'),'-d',str(path),str(repo/'tests/SelfCheck.java')],check=True)
    config=json.loads((repo/'client/pack.json').read_text('utf8'))
    for case in ['self','both','damaged','locked'] if os.name=='nt' else ['self','both','damaged']:
        game=path/('проверка '+case)
        mods=game/'mods'
        mods.mkdir(parents=True)
        home=game/'.fox-updater'
        live=mods/'FOX-Updater.jar'
        shutil.copyfile(path/'before.jar',live)
        before=live.read_bytes()
        requested='both' if case in ('both','locked') else 'self'
        if requested=='self':
            for name in config['install']:
                (game/name).parent.mkdir(parents=True,exist_ok=True)
                shutil.copyfile(repo/'client/files'/name,game/name)
        source=shutil.copytree(bundle,game/'release')
        if requested=='self':(source/'FOX-Client.zip').unlink()
        cmd=['java','-Dfixture='+str(source),'-cp',os.pathsep.join(map(str,[live,path])),'fox.updater.SelfCheck']
        if case=='damaged':
            jar=source/'FOX-Updater.jar'
            raw=bytearray(jar.read_bytes())
            raw[len(raw)//2]^=1
            jar.write_bytes(raw)
            bad=subprocess.run(cmd+[requested],cwd=game,capture_output=True,timeout=20)
            assert bad.returncode and b'Updater hash mismatch' in bad.stderr and live.read_bytes()==before
            print('PASS rejected damaged JAR')
            continue
        lock=live.open('rb') if case=='locked' else None
        try:
            subprocess.run(cmd+[requested],cwd=game,check=True,timeout=20)
            for _ in range(150):
                if (home/'status').read_text()!='pending':break
                time.sleep(.1)
            assert next((home/'backups').rglob('FOX-Updater.jar')).read_bytes()==before
            if lock:
                assert (home/'status').read_text()=='error' and live.read_bytes()==before
                assert not (home/'incomplete').exists() and not (home/'revision').exists()
                assert all(not (game/name).exists() for name in config['install'])
                print('PASS locked updater rolled back pack')
            else:
                assert (home/'status').read_text()=='done' and live.read_bytes()==(bundle/'FOX-Updater.jar').read_bytes()
                subprocess.run(cmd+['current'],cwd=game,check=True,timeout=20)
                print('PASS',requested,'after exit, backup, second launch')
        finally:
            if lock:lock.close()

if __name__=='__main__':
    with tempfile.TemporaryDirectory(prefix='fox-self-') as folder:
        test(Path(folder).resolve())
