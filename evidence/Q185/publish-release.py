from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from datetime import datetime, timezone
import hashlib
import json
import subprocess
import urllib.error
import urllib.request

root = Path(__file__).resolve().parent
repo = root / 'artifacts/repository'
rows = json.loads((root / 'artifacts/release-manifest.json').read_text())
files = [f for row in rows for f in row['files']]
for f in files:
    p = repo / f['path']
    assert p.stat().st_size == f['size']
    assert hashlib.sha256(p.read_bytes()).hexdigest() == f['sha256']

def absence(f):
    url = 'https://kotlin.directory/' + f['path']
    try:
        with urllib.request.urlopen(url, timeout=30) as response:
            code = response.status
    except urllib.error.HTTPError as e:
        code = e.code
    except Exception as e:
        code = type(e).__name__ + ': ' + str(e)
    return {'url': url, 'status': code, 'utc': datetime.now(timezone.utc).isoformat()}

with ThreadPoolExecutor(6) as pool:
    checks = list(pool.map(absence, files))
(root / 'artifacts/prepublish-absence.json').write_text(json.dumps(checks, indent=2) + '\n')
assert all(c['status'] == 404 for c in checks), [c for c in checks if c['status'] != 404]
subprocess.run(['git', 'fetch', 'origin'], cwd=root / 'coursier', check=True)
subprocess.run(['git', 'rebase', 'origin/main'], cwd=root / 'coursier', check=True)
head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root / 'coursier', text=True).strip()
assert head == '059fd20275532d149374283a173bec0593021e10', head
assert not subprocess.check_output(['git', 'status', '--porcelain'], cwd=root / 'coursier', text=True).strip()
print('All 186 candidate files returned HTTP 404; source unchanged. Publishing 2.1.33.', flush=True)
for n, row in enumerate(rows, 1):
    directory = (repo / row['files'][0]['path']).parent
    assert list(directory.glob('*.pom'))
    log = root / 'logs' / ('publish-' + row['artifact'] + '.log')
    command = ['timeout', '180', 'coursier', 'launch', '--mode', 'offline',
               'community.kotlin.maven.artifact.publishing:community-kotlin-maven-artifact-publishing:0.0.6',
               '-r', 'https://kotlin.directory', '--', '--artifact-dir', str(directory),
               '--api-url', 'https://api.kotlin.directory/upload', '--force']
    with log.open('w') as out:
        result = subprocess.run(command, stdout=out, stderr=subprocess.STDOUT)
    record = {'artifact': row['artifact'], 'version': '2.1.33', 'exitCode': result.returncode,
              'utc': datetime.now(timezone.utc).isoformat()}
    with (root / 'artifacts/publication-status.jsonl').open('a') as out:
        out.write(json.dumps(record) + '\n')
    assert result.returncode == 0, (record, log.read_text())
    print(f'Published {n}/47 io.get-coursier:{row["artifact"]}:2.1.33', flush=True)

def verify(f):
    url = 'https://kotlin.directory/' + f['path']
    target = root / 'artifacts/downloaded' / f['path']
    target.parent.mkdir(parents=True, exist_ok=True)
    with urllib.request.urlopen(url, timeout=30) as response:
        data = response.read()
    target.write_bytes(data)
    sha = hashlib.sha256(data).hexdigest()
    assert sha == f['sha256'] and len(data) == f['size'], (url, sha)
    return {'url': url, 'sha256': sha, 'size': len(data)}

with ThreadPoolExecutor(6) as pool:
    results = list(pool.map(verify, files))
(root / 'artifacts/verified-downloads.json').write_text(json.dumps(results, indent=2) + '\n')
print('All 186 published files freshly downloaded; sizes and SHA256 equal staged files.', flush=True)
