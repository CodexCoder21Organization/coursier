import concurrent.futures,datetime,hashlib,json,pathlib,subprocess,urllib.request,urllib.error,xml.etree.ElementTree as E
root=pathlib.Path(__file__).resolve().parent.parent
repo=root/'artifacts/repository'
manifest=json.loads((root/'artifacts/release-manifest.json').read_text())
files=[f for m in manifest for f in m['files']]
def absent(f):
    url='https://kotlin.directory/'+f['path']
    try:
        with urllib.request.urlopen(url,timeout=30) as response: code=response.status
    except urllib.error.HTTPError as e:code=e.code
    except Exception as e:code=type(e).__name__+': '+str(e)
    print('CHECK',code,url,flush=True)
    return {'url':url,'status':code,'checkedUtc':datetime.datetime.now(datetime.timezone.utc).isoformat()}
checks=json.loads((root/'artifacts/prepublish-absence.json').read_text())
assert len(checks)==len(files)
assert {c['url'] for c in checks}=={'https://kotlin.directory/'+f['path'] for f in files}
assert all(c['status']==404 or isinstance(c['status'],str) for c in checks), 'A present version or unexpected response must not be retried/overwritten'
attempts=[{'phase':'full-scan','checks':checks}]
# Re-read only files for which no HTTP status was obtained; all actual attempts remain evidence.
for round_number in range(1,4):
    pending=[f for f in files if next(c for c in checks if c['url']=='https://kotlin.directory/'+f['path'])['status']!=404]
    if not pending:break
    with concurrent.futures.ThreadPoolExecutor(max_workers=1) as pool:updates=list(pool.map(absent,pending))
    attempts.append({'phase':'unknown-status-read-'+str(round_number),'checks':updates})
    latest={c['url']:c for c in updates};checks=[latest.get(c['url'],c) for c in checks]
    (root/'artifacts/prepublish-recheck-attempts.json').write_text(json.dumps(attempts,indent=2))
    assert all(c['status']==404 or isinstance(c['status'],str) for c in checks), 'No overwrites of present files'
(root/'artifacts/prepublish-absence-complete.json').write_text(json.dumps(checks,indent=2))
assert all(c['status']==404 for c in checks),[c for c in checks if c['status']!=404]
print('All',len(checks),'new files confirmed absent before upload; full attempt history retained',flush=True)
subprocess.run(['git','fetch','origin','main'],cwd=root/'workspace/coursier-main-live',check=True)
assert subprocess.check_output(['git','rev-parse','origin/main'],cwd=root/'workspace/coursier-main-live',text=True).strip()=='bc395dd77e2f25e52be9ba46536e2b5d2201553f'
assert not subprocess.check_output(['git','status','--porcelain'],cwd=root/'workspace/coursier-main-live',text=True).strip()
assert subprocess.check_output(['git','rev-parse','HEAD'],cwd=root/'workspace/coursier-main-live',text=True).strip()=='bc395dd77e2f25e52be9ba46536e2b5d2201553f'
for f in files:
    local=repo/f['path']
    assert local.stat().st_size==f['size'] and hashlib.sha256(local.read_bytes()).hexdigest()==f['sha256'],f['path']
# The staged manifest is fixed before any upload, and only the publishing CLI writes remotely.
for i,m in enumerate(manifest,1):
    directory=(repo/m['files'][0]['path']).parent
    log=root/'logs'/('publish-'+m['artifact']+'.log')
    command=['timeout','180','/home/leslie/bin/coursier','launch','--mode','offline','community.kotlin.maven.artifact.publishing:community-kotlin-maven-artifact-publishing:0.0.6','-r','https://kotlin.directory','--','--artifact-dir',str(directory),'--api-url','https://api.kotlin.directory/upload','--force']
    with log.open('w') as out:result=subprocess.run(command,stdout=out,stderr=subprocess.STDOUT)
    with (root/'artifacts/publication-status.jsonl').open('a') as out:out.write(json.dumps({'artifact':m['artifact'],'exitCode':result.returncode,'utc':datetime.datetime.now(datetime.timezone.utc).isoformat()})+'\n')
    assert result.returncode==0,(m['artifact'],result.returncode,str(log))
    print(f'Published {i}/{len(manifest)} {m["artifact"]}',flush=True)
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
