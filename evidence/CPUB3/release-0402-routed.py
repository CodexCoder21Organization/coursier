import concurrent.futures,datetime,hashlib,json,pathlib,subprocess,urllib.request,urllib.error,xml.etree.ElementTree as E
root=pathlib.Path(__file__).resolve().parent.parent
repo=root/'artifacts/repository'
manifest=json.loads((root/'artifacts/release-manifest.json').read_text())
files=[f for m in manifest for f in m['files']]
# Resume retains the fixed local build; validate it again before the absence gate.
for f in files:
    p=repo/f['path']
    assert p.stat().st_size==f['size'] and hashlib.sha256(p.read_bytes()).hexdigest()==f['sha256'],p
health=[]
for i in range(3):
    with urllib.request.urlopen('https://kotlin.directory/kompile/build-kotlin-jvm/0.0.33/build-kotlin-jvm-0.0.33.pom',timeout=20) as response:
        assert response.status==200
        response.read()
        health.append({'attempt':i+1,'status':response.status,'utc':datetime.datetime.now(datetime.timezone.utc).isoformat()})
(root/'artifacts/prepublish-health-0402-routed.json').write_text(json.dumps(health,indent=2))
def absent(f):
    url='https://kotlin.directory/'+f['path']
    try:
        with urllib.request.urlopen(url,timeout=30) as response: code=response.status
    except urllib.error.HTTPError as e:code=e.code
    except Exception as e:code=type(e).__name__+': '+str(e)
    print('CHECK',code,url,flush=True)
    return {'url':url,'status':code,'checkedUtc':datetime.datetime.now(datetime.timezone.utc).isoformat()}
with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:checks=list(pool.map(absent,files))
(root/'artifacts/prepublish-absence-0402-routed.json').write_text(json.dumps(checks,indent=2))
assert all(c['status']==404 for c in checks),[c for c in checks if c['status']!=404]
print('All',len(checks),'new files absent immediately before upload',flush=True)
subprocess.run(['git','fetch','origin','main'],cwd=root/'workspace/coursier-live-0402',check=True)
assert subprocess.check_output(['git','rev-parse','origin/main'],cwd=root/'workspace/coursier-live-0402',text=True).strip()=='bc395dd77e2f25e52be9ba46536e2b5d2201553f'
assert not subprocess.check_output(['git','status','--porcelain'],cwd=root/'workspace/coursier-live-0402',text=True).strip()
evidence=root/'workspace/coursier-resume-0402/evidence/CPUB3'
import shutil
for name in ['prepublish-absence-0402-routed.json','prepublish-health-0402-routed.json','release-0402-routed.py']:
    shutil.copy2(root/'artifacts'/name,evidence/name)
findings=pathlib.Path('/home/leslie/.claude/lane-scratch-kc1126/out/CPUB3-findings.md')
with findings.open('a') as out:
    out.write('\nOBSERVED — Fresh complete absence gate succeeded: all 186 files across 47 coordinates returned actual HTTP 404 immediately before upload; three preceding health probes returned HTTP 200. Exact main and local file digests rechecked. Publishing candidate 2.1.32 using publisher CLI 0.0.6 API mode. No existing version is overwritten.\n')
shutil.copy2(findings,evidence/'findings.md')
subprocess.run(['git','add','evidence/CPUB3'],cwd=evidence.parent.parent,check=True)
subprocess.run(['git','-c','user.name=Codex','-c','user.email=codex@openai.com','commit','-m','Record complete version absence gate before publication'],cwd=evidence.parent.parent,check=True)
subprocess.run(['git','push','origin','HEAD'],cwd=evidence.parent.parent,check=True)
# The staged manifest is fixed before any upload, and only the publishing CLI writes remotely.
for i,m in enumerate(manifest,1):
    directory=(repo/m['files'][0]['path']).parent
    log=root/'logs'/('publish-routed-'+m['artifact']+'.log')
    command=['timeout','180','/home/leslie/bin/coursier','launch','--mode','offline','--fork','--java-opt=-Djdk.net.hosts.file='+str(root/'artifacts/upload-hosts-0402'),'community.kotlin.maven.artifact.publishing:community-kotlin-maven-artifact-publishing:0.0.6','-r','https://kotlin.directory','--','--artifact-dir',str(directory),'--api-url','https://api.kotlin.directory/upload','--force']
    with log.open('w') as out:result=subprocess.run(command,stdout=out,stderr=subprocess.STDOUT)
    with (root/'artifacts/publication-status-routed.jsonl').open('a') as out:out.write(json.dumps({'artifact':m['artifact'],'exitCode':result.returncode,'utc':datetime.datetime.now(datetime.timezone.utc).isoformat()})+'\n')
    assert result.returncode==0,(m['artifact'],result.returncode,str(log))
    print(f'Published {i}/{len(manifest)} {m["artifact"]}',flush=True)
health=[]
for i in range(3):
    with urllib.request.urlopen('https://kotlin.directory/kompile/build-kotlin-jvm/0.0.33/build-kotlin-jvm-0.0.33.pom',timeout=20) as response:
        assert response.status==200
        response.read()
        health.append({'attempt':i+1,'status':response.status,'utc':datetime.datetime.now(datetime.timezone.utc).isoformat()})
(root/'artifacts/preverify-health-0402.json').write_text(json.dumps(health,indent=2))
def verify(f):
    url='https://kotlin.directory/'+f['path']
    digest=hashlib.sha256();size=0
    target=root/'artifacts/downloaded'/f['path'];target.parent.mkdir(parents=True,exist_ok=True)
    with urllib.request.urlopen(url,timeout=30) as response,target.open('wb') as out:
        while b:=response.read(65536):digest.update(b);size+=len(b);out.write(b)
    result={'url':url,'expectedSha256':f['sha256'],'downloadedSha256':digest.hexdigest(),'size':size}
    assert digest.hexdigest()==f['sha256'] and size==f['size'],result
    return result
with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:results=list(pool.map(verify,files))
(root/'artifacts/verified-downloads.json').write_text(json.dumps(results,indent=2))
print('Verified SHA-256 equality for all',len(results),'published files',flush=True)
