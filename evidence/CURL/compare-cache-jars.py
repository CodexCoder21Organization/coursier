import pathlib, zipfile, subprocess, json, difflib
root=pathlib.Path(__file__).resolve().parent/'jars'
rows=json.loads((root/'class-inventory.json').read_text())
for version in ('2.1.30','2.1.31'):
 jar=root/f'coursier-cache_2.13-{version}.jar'
 with zipfile.ZipFile(jar) as z:
  names=sorted(n for n in z.namelist() if n.endswith('.class'))
 classes=[n[:-6].replace('/','.') for n in names]
 proc=subprocess.run(['javap','-c','-p','-s','-classpath',str(jar),*classes],text=True,capture_output=True,timeout=180,check=True)
 (root/f'{version}-javap.txt').write_text(proc.stdout)
 # javap emits one Compiled-from header per class, in command argument order.
 sections=proc.stdout.split('Compiled from ')[1:]
 assert len(sections)==len(names),(len(sections),len(names))
 for name,section in zip(names,sections):
  path=root/version/(name+'.txt');path.parent.mkdir(parents=True,exist_ok=True);path.write_text('Compiled from '+section)
for row in rows:
 n=row['name'];a=root/'2.1.30'/(n+'.txt');b=root/'2.1.31'/(n+'.txt')
 x=a.read_text() if a.exists() else '';y=b.read_text() if b.exists() else ''
 row['javap_equal']=x==y;row['old_javap_bytes']=len(x);row['new_javap_bytes']=len(y)
 if x!=y:
  p=root/'diffs'/(n+'.diff');p.parent.mkdir(parents=True,exist_ok=True)
  p.write_text(''.join(difflib.unified_diff(x.splitlines(True),y.splitlines(True),fromfile='2.1.30/'+n,tofile='2.1.31/'+n)))
(root/'class-comparison.json').write_text(json.dumps(rows,indent=2)+'\n')
print('Class union:',len(rows),'Raw-byte differences:',sum(not r['identical'] for r in rows),'javap differences:',sum(not r['javap_equal'] for r in rows))
for r in rows:
 if not r['javap_equal']: print(r['name'],r['old_size'],r['new_size'],r['old_javap_bytes'],r['new_javap_bytes'])
