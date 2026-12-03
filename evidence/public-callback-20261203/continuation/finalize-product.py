from pathlib import Path
import subprocess,json,shutil,hashlib,datetime
root=Path.cwd(); repo=root/'workspace/coursier'; ev=root/'workspace/evidence'; rec=root/'records'; dest=ev/'evidence/public-callback-20261203/continuation'; branch='fix/retain-structure-lock-coordination-20261202'; pr='https://github.com/CodexCoder21Organization/coursier/pull/12'; expected='4a86d9c89328cd1de50687ed1f108a214f4279c8'; helper='modules/cache/jvm/src/test/java/coursier/paths/StructureLockReentryProbe.java'; production='modules/paths/src/main/java/coursier/paths/CachePath.java'
def run(args,cwd=repo):return subprocess.run(args,cwd=cwd,check=True)
subprocess.run(['python3','make-ledger.py'],check=True)
assert hashlib.sha256((repo/helper).read_bytes()).hexdigest()=='874840c53ab6b190f03728065a0c9cae10eb912960806ad33bd596aca9ab4bb0'
assert (repo/production).read_bytes()==subprocess.check_output(['git','show',expected+':'+production],cwd=repo)
run(['git','fetch','origin']); run(['git','-c','rebase.autoStash=true','rebase','origin/main'])
assert subprocess.check_output(['git','rev-parse','origin/main'],cwd=repo,text=True).strip()=='bc395dd77e2f25e52be9ba46536e2b5d2201553f','Main changed; fresh validation needed'
snapshot=json.loads(subprocess.check_output(['gh','pr','view',pr,'--json','id,state,headRefOid,statusCheckRollup'],text=True)); (rec/'pr-prepush.json').write_text(json.dumps(snapshot,indent=2)); assert snapshot['state']=='OPEN' and snapshot['headRefOid']==expected
run(['git','diff','--check']); assert subprocess.check_output(['git','diff','--name-only',expected,'744dddac608e7b3f6571ee023a246467b0100d30'],cwd=repo,text=True).strip()==helper
run(['git','restore','--',helper]); run(['git','merge','--ff-only','744dddac608e7b3f6571ee023a246467b0100d30']); head=subprocess.check_output(['git','rev-parse','HEAD'],cwd=repo,text=True).strip(); (rec/'product-head.txt').write_text(head+'\n')
for file in rec.glob('green-*'):
 if file.suffix in ['.xml','.log','.json']:shutil.copy2(file,dest/file.name)
for name in ['first-attempt-ledger.md','first-attempt-ledger.json','provenance.json','red-verified.json','pr-prepush.json','product-head.txt','odd-driver.log','even-driver.log','ten-runs.json']:shutil.copy2(rec/name,dest/name)
shutil.copy2(root/'parallel-register.py',dest/'parallel-register.py'); shutil.copy2(root/'make-ledger.py',dest/'make-ledger.py')
(dest/'status.md').write_text((dest/'status.md').read_text()+'\n'+datetime.datetime.now(datetime.timezone.utc).isoformat()+' All ten native corrected package executions pass 25/25, with every case passing ten of ten first attempts. No failures/errors/skips/retry records. Product helper commit: https://github.com/CodexCoder21Organization/coursier/commit/'+head+' . Only the helper changes from the specified product head. Independent review remains with the coordinating session.\n')
run(['git','add','evidence/public-callback-20261203'],ev); run(['git','commit','-m','Record ten first-attempt package passes for public callbacks'],ev);run(['git','push','origin','wip/hfsweep-public-callback-evidence-20261203'],ev)
run(['git','push','origin',branch]); remote=subprocess.check_output(['git','ls-remote','origin','refs/heads/'+branch],cwd=repo,text=True).split()[0]; assert remote==head
body=(rec/'pr-body-draft.md').read_text().replace('RESTORED_VALIDATION_PENDING',f'''On helper commit `{head}`, native `./mill --no-server 'cache.jvm[2.13.16].test.testOnly' 'coursier.paths.*'` passed 25/25 in each of ten independent package executions through `localjvm`. All 25 cases pass ten of ten: 250 first-attempt passes. Every native XML contains exactly one record per case, zero failures/errors/skips and no retry/rerun/flaky records. [The per-case first-attempt ledger, native XML, logs and commands](https://github.com/CodexCoder21Organization/coursier/tree/wip/hfsweep-public-callback-evidence-20261203/evidence/public-callback-20261203/continuation). Two fresh isolated checkouts used the exact same helper/production inputs; no test parameters or resource limits changed. Production CachePath.java remains byte-for-byte equal to `4a86d9c89328cd1de50687ed1f108a214f4279c8`.''')
(rec/'pr-body.md').write_text(body)
query='mutation($id:ID!,$body:String!){updatePullRequest(input:{pullRequestId:$id,body:$body}){pullRequest{id url headRefOid}}}'
payload={'query':query,'variables':{'id':snapshot['id'],'body':body}}
res=subprocess.run(['gh','api','graphql','--input','-'],input=json.dumps(payload),text=True,capture_output=True,check=True); (rec/'description-update.json').write_text(res.stdout); assert not json.loads(res.stdout).get('errors')
print('PRODUCT PUSHED',head,flush=True)
