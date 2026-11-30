from pathlib import Path
import hashlib,json,os,subprocess,zipfile,urllib.request,datetime
root=Path(__file__).resolve().parent;logs=root.parent/'logs'
env=dict(os.environ,COURSIER_MIRRORS=str(root/'empty-mirrors'))
manifest=json.loads((root/'release-manifest.json').read_text()); results=[]
for version in ['2.1.32']:
 health=[]
 for i in range(3):
  with urllib.request.urlopen('https://kotlin.directory/kompile/build-kotlin-jvm/0.0.33/build-kotlin-jvm-0.0.33.pom',timeout=20) as response:
   assert response.status==200;response.read()
   health.append({'attempt':i+1,'status':response.status,'utc':datetime.datetime.now(datetime.timezone.utc).isoformat()})
 (root/('consumer-'+version+'-health.json')).write_text(json.dumps(health,indent=2))
 cache=root/('consumer-'+version+'-cache'); assert not cache.exists(),cache
 # Use only kotlin.directory; its upstream repository proxy serves external dependencies.
 command=['timeout','600','/home/leslie/bin/cs','fetch','--no-default','-r','https://kotlin.directory','--cache',str(cache),'--classpath','io.get-coursier:interface:'+version]
 with (root/('consumer-'+version+'-classpath.txt')).open('w') as out,(logs/('consumer-'+version+'-resolve.log')).open('w') as err:
  proc=subprocess.run(command,stdout=out,stderr=err,env=env)
 assert proc.returncode==0,proc.returncode
 paths=[Path(p) for p in (root/('consumer-'+version+'-classpath.txt')).read_text().strip().split(os.pathsep)]
 assert all(p.is_file() for p in paths)
 providers={name:[] for name in ['coursierapi/Cache.class','coursier/cache/CacheUrl$.class','coursier/cache/CacheLocks$.class']}
 for p in paths:
  with zipfile.ZipFile(p) as jar:
   names=set(jar.namelist())
   for name in providers:
    if name in names:providers[name].append(str(p))
  if p.name.endswith('-'+version+'.jar'):
   assert '/https/kotlin.directory/io/get-coursier/' in str(p),p
   digest=hashlib.sha256(p.read_bytes()).hexdigest()
   if version=='2.1.32':
    expected=next(f for m in manifest for f in m['files'] if f['path'].endswith('/'+p.name))
    assert expected['sha256']==digest,p
 for name,ps in providers.items():assert len(ps)==1 and ps[0].endswith('-'+version+'.jar'),(name,ps)
 (root/('consumer-'+version+'-providers.json')).write_text(json.dumps(providers,indent=2))
cpnew=(root/'consumer-2.1.32-classpath.txt').read_text().strip();classes=root/'probe-classes';classes.mkdir()
cmd=['javac','-cp',cpnew,'-d',str(classes),str(root/'HandlerProbe.java'),str(root/'probe-source/coursier/cache/protocol/R98fallbackHandler.java'),str(root/'SharedDownloadCaller.java')]
with (logs/'consumer-compile.log').open('w') as out:proc=subprocess.run(cmd,stdout=out,stderr=subprocess.STDOUT)
assert proc.returncode==0,proc.returncode
for version,expected in [('2.1.32',0)]:
 cp=(root/('consumer-'+version+'-classpath.txt')).read_text().strip()
 with (logs/('handler-'+version+'.log')).open('w') as out:
  proc=subprocess.run(['timeout','120','java','-cp',str(classes)+os.pathsep+cp,'HandlerProbe'],stdout=out,stderr=subprocess.STDOUT,env=env)
 result={'version':version,'exitCode':proc.returncode,'expectedPass':expected==0,'firstAttempt':True};results.append(result)
 print(result,flush=True)
 text=(logs/('handler-'+version+'.log')).read_text()
 if expected==0:assert proc.returncode==0 and 'PASS:' in text,text
 else:assert proc.returncode not in [0,124] and 'unknown protocol: r98fallback' in text,text
(root/'handler-new-result.json').write_text(json.dumps(results,indent=2))
with (logs/'shared-download-proof.log').open('w') as out:
 proc=subprocess.run(['timeout','300','python3',str(root/'shared-download-proof.py')],stdout=out,stderr=subprocess.STDOUT,env=env)
assert proc.returncode==0,proc.returncode
print('Published-only probes complete, fresh independent caches, first attempts',flush=True)
