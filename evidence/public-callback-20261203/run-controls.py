from pathlib import Path
import subprocess, shutil, sys, xml.etree.ElementTree as ET, json, datetime
lane = Path(__file__).resolve().parent.parent
repo = lane/'workspace/coursier'
records = lane/'records'
production = repo/'modules/paths/src/main/java/coursier/paths/CachePath.java'
xml = repo/'out/cache/jvm/2.13.16/test/testOnly.dest/test-report.xml'
phase = sys.argv[1]
selection = 'coursier.paths.StructureLockReentryTests'
def capture(name, code):
    (records/(name+'.exit')).write_text(str(code)+'\n')
    if not xml.exists(): raise RuntimeError('Native XML missing for '+name)
    shutil.copyfile(xml, records/(name+'.xml'))
    root=ET.parse(xml).getroot()
    cases=root.findall('.//testcase')
    failed=[c for c in cases if c.find('failure') is not None or c.find('error') is not None]
    identities=[(c.attrib.get('classname'),c.attrib.get('name')) for c in cases]
    if len(identities)!=len(set(identities)): raise RuntimeError('Duplicate XML identities for '+name)
    if any('retry' in node.tag.lower() or 'rerun' in node.tag.lower() or 'flaky' in node.tag.lower() for node in root.iter()):
        raise RuntimeError('Unexpected retry XML record in '+name)
    row={'name':name,'exit':code,'tests':len(cases),'failed':len(failed),'skipped':len(root.findall('.//skipped')),
         'cases':[{'name':c.attrib.get('name'),'attempts':1,'failed':c in failed,'seconds':c.attrib.get('time')} for c in cases]}
    (records/(name+'.counts.json')).write_text(json.dumps(row,indent=2)+'\n')
    print(datetime.datetime.now(datetime.timezone.utc).isoformat(),name,code,len(cases),len(failed),flush=True)
    return row

def run(name, selector=selection):
    if xml.exists(): xml.unlink()
    with (records/(name+'.log')).open('w') as log:
        code=subprocess.run(['./mill','--no-server','cache.jvm[2.13.16].test.testOnly',selector],cwd=repo,stdout=log,stderr=subprocess.STDOUT,timeout=600).returncode
    return capture(name,code)

if phase=='capture-first-red':
    capture('red-01',1)
elif phase=='red':
    for i in range(2,11):
        row=run('red-%02d'%i)
        if row['tests']!=12 or row['failed']<1 or row['skipped']:
            raise RuntimeError('Red control did not run all twelve cases and fail: '+str(row))
elif phase=='main':
    production.write_bytes(subprocess.check_output(['git','show','origin/main:modules/paths/src/main/java/coursier/paths/CachePath.java'],cwd=repo))
    try:
        run('main-control')
    finally:
        production.write_bytes((records/'CachePath-corrected.java').read_bytes())
elif phase=='green':
    for i in range(1,11):
        row=run('green-%02d'%i)
        if row['exit'] or row['tests']!=12 or row['failed'] or row['skipped']:
            raise RuntimeError('First-attempt corrected control failed: '+str(row))
elif phase=='package':
    row=run('package-final','coursier.paths.*')
    if row['exit'] or row['tests']!=25 or row['failed'] or row['skipped']:
        raise RuntimeError('Final package first-attempt control failed: '+str(row))
else: raise RuntimeError('Unknown phase '+phase)
