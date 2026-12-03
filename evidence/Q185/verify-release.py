from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import hashlib
import json
import urllib.request
import xml.etree.ElementTree as E
import zipfile

root = Path(__file__).resolve().parent
downloaded = root / 'artifacts/downloaded/io/get-coursier/coursier-paths/2.1.33'
source = root / 'coursier/modules/paths/src/main/java/coursier/paths/CachePath.java'
def sha(data):
    return hashlib.sha256(data).hexdigest()
expected = 'ef90815310fa258de967c6955d0cd919899c3d719970f604963709d248cc808e'
with zipfile.ZipFile(downloaded / 'coursier-paths-2.1.33-sources.jar') as jar:
    paths = [n for n in jar.namelist() if n.endswith('/CachePath.java')]
    assert paths == ['main/java/coursier/paths/CachePath.java'], paths
    published_source = jar.read(paths[0])
assert sha(published_source) == sha(source.read_bytes()) == expected
with zipfile.ZipFile(downloaded / 'coursier-paths-2.1.33.jar') as jar:
    binary = jar.read('coursier/paths/CachePath.class')
jar_metadata = json.loads((root / 'coursier/out/paths/jar.json').read_text())['value']
built_jar = Path(jar_metadata[jar_metadata.index(':/') + 1:])
with zipfile.ZipFile(built_jar) as jar:
    assert sha(binary) == sha(jar.read('coursier/paths/CachePath.class'))

artifacts = (root / 'audit/artifacts-2.1.32.txt').read_text().splitlines()
metadata_dir = root / 'artifacts/published-metadata'
metadata_dir.mkdir(exist_ok=True)
def metadata(artifact):
    url = f'https://kotlin.directory/io/get-coursier/{artifact}/maven-metadata.xml'
    with urllib.request.urlopen(url, timeout=30) as response:
        data = response.read()
    (metadata_dir / (artifact + '.xml')).write_bytes(data)
    node = E.fromstring(data)
    versions = [v.text for v in node.findall('.//versions/version')]
    assert '2.1.33' in versions, artifact
    return {'artifact': artifact, 'url': url, 'versionPresent': '2.1.33',
            'latest': node.findtext('.//latest'), 'release': node.findtext('.//release')}
with ThreadPoolExecutor(6) as pool:
    rows = list(pool.map(metadata, artifacts))
result = {'coursierHead': '059fd20275532d149374283a173bec0593021e10',
          'version': '2.1.33', 'artifactCount': len(rows),
          'cachePathSourceSha256': expected, 'cachePathClassSha256': sha(binary),
          'publishedSourceEqualsDefaultBranch': True,
          'publishedClassEqualsBuiltJar': True, 'metadata': rows}
(root / 'artifacts/repair-verification.json').write_text(json.dumps(result, indent=2) + '\n')
print(json.dumps({k: v for k, v in result.items() if k != 'metadata'}, indent=2))
