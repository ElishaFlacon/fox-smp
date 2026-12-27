"""Build the client-only Fabric mod and sign a cumulative pack from client/."""
import argparse, base64, hashlib, json, os, re, subprocess, zipfile
from pathlib import Path
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

root=Path(__file__).resolve().parents[1]
src=root/'updater'
out=root/'build'
keyfile=Path(os.environ.get('LOCALAPPDATA',Path.home()/'.config'))/'FoxSMP'/'release-ed25519.pem'
pubfile=src/'fox-release.pub'
def signing_key():
    key=serialization.load_pem_private_key(keyfile.read_bytes(),password=None)
    if base64.b64encode(key.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo))!=pubfile.read_bytes().strip():
        raise ValueError('Different signing key')
    return key

def init():
    if pubfile.exists() or keyfile.exists():raise FileExistsError('Refusing to overwrite an existing key')
    keyfile.parent.mkdir(parents=True,exist_ok=True)
    key=Ed25519PrivateKey.generate()
    with os.fdopen(os.open(keyfile,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'wb') as f:
        f.write(key.private_bytes(serialization.Encoding.PEM,serialization.PrivateFormat.PKCS8,serialization.NoEncryption()))
    pubfile.write_bytes(base64.b64encode(key.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo))+b'\n')

def build():
    import tempfile
    meta=json.loads((src/'fabric.mod.json').read_text('utf8'))
    assert meta['id']=='foxupdater' and meta['environment']=='client'
    assert re.fullmatch(r'\d+\.\d+\.\d+\+26\.4',meta['version'])
    cache=Path(os.environ['FOX_MC_CACHE']).resolve()
    cp=os.pathsep.join(map(str,[cache/'client.jar',cache/'cp/*',cache/'*']))
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(['javac','-proc:none','--release','25','-encoding','UTF-8','-d',tmp,'-cp',cp,*map(str,sorted(src.rglob('*.java')))],check=True)
        with zipfile.ZipFile(out/'FOX-Updater.jar','w') as z:
            for name in ['fabric.mod.json','fox-release.pub']:
                z.writestr(zipfile.ZipInfo(name),(src/name).read_bytes(),compress_type=8)
            z.writestr(zipfile.ZipInfo('fox-updater.version'),meta['version'].encode('ascii'))
            for f in sorted(Path(tmp).rglob('*.class')):
                z.writestr(zipfile.ZipInfo(f.relative_to(tmp).as_posix()),f.read_bytes(),compress_type=8)
    print(out/'FOX-Updater.jar')

def sha(f): return hashlib.sha256(f.read_bytes()).hexdigest()
def pack():
    key=signing_key()
    config=json.loads((root/'client/pack.json').read_text('utf8'))
    rev=config['revision']
    assert isinstance(rev,int) and rev>0
    base=root/'client/files'
    rows=[]
    for path,prior in sorted(config['remove'].items()):
        rows.append(f'-\t{path}\t0\t{prior}\t-')
    bundle=out/'FOX-Client.zip'
    with zipfile.ZipFile(bundle,'w') as z:
        for path,prior in sorted(config['install'].items()):
            f=(base/path).resolve(strict=True)
            assert f.is_relative_to(base.resolve()) and f.is_file()
            if path.startswith('mods/'):
                with zipfile.ZipFile(f) as mod:
                    meta=json.loads(mod.read('fabric.mod.json'))
                    assert meta.get('environment')!='server' and meta['id']!='foxupdater'
            z.writestr(zipfile.ZipInfo(path),f.read_bytes(),compress_type=8)
            rows.append(f'+\t{path}\t{f.stat().st_size}\t{sha(f)}\t{prior}')
    headline=config['headline']
    assert 0<len(headline)<=60 and not any(ch in headline for ch in '\t\r\n')
    updater=out/'FOX-Updater.jar'
    with zipfile.ZipFile(updater) as jar:
        version=jar.read('fox-updater.version').decode('ascii')
        assert jar.read('fabric.mod.json')==(src/'fabric.mod.json').read_bytes()
        assert json.loads(jar.read('fabric.mod.json'))['version']==version
        assert jar.read('fox-release.pub')==pubfile.read_bytes()
    common=f"26.4\t{rev}\t{bundle.stat().st_size}\t{sha(bundle)}\t{headline}"
    # Keep the original signed feed intact for 1.0.x clients.
    for file,header in [('fox-update.txt','FOX1\t'+common),
                        ('fox-update-v2.txt',f'FOX2\t{common}\t{version}\t{updater.stat().st_size}\t{sha(updater)}')]:
        body=('\n'.join([header,*rows])+'\n').encode()
        (out/file).write_bytes(base64.b64encode(key.sign(body))+b'\n'+body)
    subprocess.run(['java','-cp',str(out/'FOX-Updater.jar'),'fox.updater.Installer','verify',str(out)],check=True)
    print('Release tag: 26.4-r'+str(rev))

if __name__=='__main__':
    args=argparse.ArgumentParser()
    args.add_argument('action',choices=['init','build','pack','all'])
    mode=args.parse_args().action
    out.mkdir(exist_ok=True)
    if mode=='init':init()
    if mode in ('build','all'):build()
    if mode in ('pack','all'):pack()
