from pathlib import Path
import subprocess, os, shutil, json, datetime, collections, xml.etree.ElementTree as ET
root=Path.cwd(); repo=root/'workspace/coursier'; rec=root/'records'; env=os.environ.copy(); env['JAVA_HOME']='/opt/java'; env['PATH']='/opt/java/bin:'+env['PATH']
wrapper='/tmp/claude-501/-code/b01594d9-0e6b-4995-81b0-c26025e4dfa1/scratchpad/bin/localjvm'
report=repo/'out/cache/jvm/2.13.16/test/testOnly.dest/test-report.xml'
rows=[]
for n in range(1,11):
    subprocess.run(['git','fetch','origin'],cwd=repo,check=True)
    subprocess.run(['git','-c','rebase.autoStash=true','rebase','origin/main'],cwd=repo,check=True)
    assert subprocess.check_output(['git','diff','4a86d9c89328cd1de50687ed1f108a214f4279c8','--','modules/paths/src/main/java/coursier/paths/CachePath.java'],cwd=repo)==b''
    if report.exists(): report.unlink()
    cmd=[wrapper,'./mill','--no-server','cache.jvm[2.13.16].test.testOnly','coursier.paths.*']
    start=datetime.datetime.now(datetime.timezone.utc).isoformat()
    print('START',n,start,flush=True)
    with (rec/f'green-{n:02}.log').open('w') as log:
        run=subprocess.run(cmd,cwd=repo,env=env,stdout=log,stderr=subprocess.STDOUT,timeout=1800)
    if not report.exists(): raise RuntimeError(f'run {n}: missing XML; exit {run.returncode}')
    shutil.copy2(report,rec/f'green-{n:02}.xml')
    tree=ET.parse(report); cases=tree.findall('.//testcase'); counts=collections.Counter((c.get('classname'),c.get('name')) for c in cases)
    failures=[c.get('name') for c in cases if any(c.find(x) is not None for x in ['failure','error','skipped'])]
    extra=[e.tag for e in tree.iter() if any(s in e.tag.lower() for s in ['retry','rerun','flaky'])]
    row={'run':n,'start':start,'exit':run.returncode,'tests':len(cases),'attempts':{a+' :: '+b:v for (a,b),v in counts.items()},'failures':failures,'retry_records':extra}
    rows.append(row); (rec/'ten-runs.json').write_text(json.dumps(rows,indent=2))
    print('END',n,'exit',run.returncode,'tests',len(cases),'failures',failures,flush=True)
    if run.returncode or failures or extra or len(cases)!=25 or any(v!=1 for v in counts.values()): raise RuntimeError('first-attempt gate failed')
print('ALL TEN PASS',flush=True)
