from pathlib import Path
import hashlib
import json
import shutil
import xml.etree.ElementTree as E
import zipfile

root = Path(__file__).resolve().parent
version = '2.1.33'
repo = root / 'artifacts/repository'
dest = repo / 'io/get-coursier/interface' / version
dest.mkdir(parents=True, exist_ok=True)
src = root / 'CoursierInterface/interface/target/scala-2.13'
for ext in ['jar', 'pom']:
    shutil.copy2(src / f'interface-{version}.{ext}', dest)
expected = set((root / 'audit/artifacts-2.1.32.txt').read_text().splitlines())
ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
rows = []
for pom in sorted(repo.glob(f'io/get-coursier/*/{version}/*.pom')):
    node = E.parse(pom).getroot()
    artifact = node.findtext('m:artifactId', namespaces=ns)
    assert node.findtext('m:groupId', namespaces=ns) == 'io.get-coursier'
    assert node.findtext('m:version', namespaces=ns) == version
    deps = [{tag: d.findtext('m:' + tag, namespaces=ns)
             for tag in ['groupId', 'artifactId', 'version', 'scope']}
            for d in node.findall('m:dependencies/m:dependency', ns)]
    for dep in deps:
        if dep['groupId'] == 'io.get-coursier' and dep['artifactId'] in expected:
            assert dep['version'] == version, (artifact, dep)
    if artifact == 'interface':
        assert {d['artifactId'] for d in deps if d['groupId'] == 'io.get-coursier'} == {
            'coursier_2.13', 'coursier-jvm_2.13'}
        with zipfile.ZipFile(pom.parent / f'interface-{version}.jar') as jar:
            assert not any(n.startswith(('coursier/cache/', 'coursier/paths/', 'coursierapi/shaded/'))
                           for n in jar.namelist())
    files = [{'path': str(f.relative_to(repo)),
              'sha256': hashlib.sha256(f.read_bytes()).hexdigest(),
              'size': f.stat().st_size}
             for f in sorted(pom.parent.iterdir()) if f.is_file()]
    rows.append({'artifact': artifact, 'dependencies': deps, 'files': files})
assert {r['artifact'] for r in rows} == expected
assert len(rows) == 47
assert sum(len(r['files']) for r in rows) == 186
(root / 'artifacts/release-manifest.json').write_text(json.dumps(rows, indent=2) + '\n')
(root / 'artifacts/coordinates.txt').write_text(''.join(
    f'io.get-coursier:{r["artifact"]}:{version}\n' for r in rows))
print('Validated 47 coordinates and 186 files; all release-family dependencies use', version)
