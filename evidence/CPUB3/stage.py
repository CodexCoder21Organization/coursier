from pathlib import Path
import shutil,json,xml.etree.ElementTree as E,hashlib
root=Path(__file__).resolve().parent.parent;repo=root/'artifacts/repository';dest=repo/'io/get-coursier/interface/2.1.32';dest.mkdir(parents=True,exist_ok=True)
src=root/'workspace/CoursierInterface/interface/target/scala-2.13'
for ext in ['jar','pom']:shutil.copy2(src/f'interface-2.1.32.{ext}',dest)
poms=sorted(repo.glob('io/get-coursier/*/2.1.32/*.pom'));assert len(poms)==47,len(poms)
ns={'m':'http://maven.apache.org/POM/4.0.0'};inv=[];names={p.parent.parent.name for p in poms}
for p in poms:
 r=E.parse(p).getroot();m=r.findtext('m:artifactId',namespaces=ns);assert r.findtext('m:version',namespaces=ns)=='2.1.32'
 deps=[{tag:d.findtext('m:'+tag,namespaces=ns) for tag in ['groupId','artifactId','version','scope']} for d in r.findall('m:dependencies/m:dependency',ns)]
 for d in deps:
  if d['groupId']=='io.get-coursier' and d['artifactId'] in names:assert d['version']=='2.1.32',(m,d)
 if m=='interface':assert {d['artifactId'] for d in deps if d['groupId']=='io.get-coursier'}=={'coursier_2.13','coursier-jvm_2.13'}
 inv.append({'artifact':m,'dependencies':deps,'files':[{ 'path':str(f.relative_to(repo)), 'sha256':hashlib.sha256(f.read_bytes()).hexdigest(),'size':f.stat().st_size} for f in sorted(p.parent.iterdir())]})
assert sum(len(x['files']) for x in inv)==186
(root/'artifacts/release-manifest.json').write_text(json.dumps(inv,indent=2))
(root/'artifacts/SHA256SUMS').write_text(''.join(f["sha256"]+'  '+f['path']+'\n' for x in inv for f in x['files']))
print('Validated 47 POMs, 186 files; interface runtime dependencies:',next(x['dependencies'] for x in inv if x['artifact']=='interface'))

old=json.loads((root/'workspace/release-records/evidence/CPUB2/release-manifest.json').read_text())
assert {m['artifact'] for m in old}=={m['artifact'] for m in inv}
(root/'artifacts/coordinates.txt').write_text(''.join('io.get-coursier:'+m['artifact']+':2.1.32\n' for m in inv))
