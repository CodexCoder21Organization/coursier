from pathlib import Path
import json,os,subprocess,zipfile,urllib.request,datetime
root=Path(__file__).resolve().parent;logs=root.parent/'logs'
env=dict(os.environ,COURSIER_MIRRORS=str(root/'empty-mirrors'))
version='2.1.31'
health=[]
for i in range(3):
 with urllib.request.urlopen('https://kotlin.directory/kompile/build-kotlin-jvm/0.0.33/build-kotlin-jvm-0.0.33.pom',timeout=20) as response:
  assert response.status==200;response.read()
  health.append({'attempt':i+1,'status':response.status,'utc':datetime.datetime.now(datetime.timezone.utc).isoformat()})
(root/('consumer-'+version+'-health.json')).write_text(json.dumps(health,indent=2))
cache=root/'consumer-baseline-0402-2.1.31-cache';assert not cache.exists()
cpfile=root/'consumer-baseline-0402-2.1.31-classpath.txt'
command=['timeout','600','/home/leslie/bin/cs','fetch','--no-default','-r','https://kotlin.directory','-r','https://repo1.maven.org/maven2','--cache',str(cache),'--classpath','io.get-coursier:interface:'+version]
with cpfile.open('w') as out,(logs/'consumer-old-baseline-0402-resolve.log').open('w') as err:
 result=subprocess.run(command,stdout=out,stderr=err,env=env)
assert result.returncode==0,result.returncode
cp=cpfile.read_text().strip();paths=[Path(p) for p in cp.split(os.pathsep)];assert all(p.is_file() for p in paths)
providers={name:[] for name in ['coursierapi/Cache.class','coursier/cache/CacheUrl$.class','coursier/cache/CacheLocks$.class']}
for path in paths:
 with zipfile.ZipFile(path) as jar:
  for name in providers:
   if name in jar.namelist():providers[name].append(str(path))
 if path.name.endswith('-'+version+'.jar'):assert '/https/kotlin.directory/io/get-coursier/' in str(path),path
for name,ps in providers.items():assert len(ps)==1 and ps[0].endswith('-'+version+'.jar'),(name,ps)
(root/'consumer-old-baseline-0402-providers.json').write_text(json.dumps(providers,indent=2))
classes=root/'probe-classes-old-0402';classes.mkdir()
with (logs/'consumer-old-baseline-0402-compile.log').open('w') as out:
 result=subprocess.run(['javac','-cp',cp,'-d',str(classes),str(root/'HandlerProbe.java'),str(root/'probe-source/coursier/cache/protocol/R98fallbackHandler.java')],stdout=out,stderr=subprocess.STDOUT)
assert result.returncode==0,result.returncode
with (logs/'handler-old-baseline-0402.log').open('w') as out:
 result=subprocess.run(['timeout','120','java','-cp',str(classes)+os.pathsep+cp,'HandlerProbe'],stdout=out,stderr=subprocess.STDOUT,env=env)
output=(logs/'handler-old-baseline-0402.log').read_text()
assert result.returncode not in [0,124] and 'unknown protocol: r98fallback' in output,output
(root/'consumer-old-baseline-0402-result.json').write_text(json.dumps({'version':version,'exitCode':result.returncode,'result':'expected public-API failure','firstAttempt':True,'freshCache':str(cache),'providers':providers},indent=2))
print('PASS baseline proof: published 2.1.31 fails with unknown protocol: r98fallback on the first probe invocation',flush=True)
