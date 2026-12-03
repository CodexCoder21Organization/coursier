from pathlib import Path
import xml.etree.ElementTree as ET, collections, json, hashlib
r=Path('records'); files=sorted(r.glob('green-*.xml')); assert len(files)==10, len(files)
allcases={}; runrows=[]
for file in files:
 row=json.loads(file.with_suffix('.counts.json').read_text()); assert row['exit']==0 and row['tests']==25 and not row['failures'] and not row['retry_records']
 t=ET.parse(file); cases=t.findall('.//testcase'); counts=collections.Counter((c.get('classname'),c.get('name')) for c in cases)
 assert len(cases)==25 and len(counts)==25 and set(counts.values())=={1}
 assert not any(c.find(x) is not None for c in cases for x in ['failure','error','skipped'])
 assert not [e for e in t.iter() if any(x in e.tag.lower() for x in ['retry','rerun','flaky'])]
 if allcases: assert set(allcases)==set(counts)
 for key in counts:allcases[key]=allcases.get(key,0)+1
 runrows.append({'file':file.name,'tests':25,'first_attempt_pass':25,'failure':0,'error':0,'skipped':0,'sha256':hashlib.sha256(file.read_bytes()).hexdigest()})
assert set(allcases.values())=={10}
text='# Ten native package executions\n\nCommand each time: `localjvm ./mill --no-server \'cache.jvm[2.13.16].test.testOnly\' \'coursier.paths.*\'`, with JAVA_HOME=/opt/java (Temurin 21.0.13.1), repository Java 8 target. Each run fetches/rebases first and verifies CachePath.java still equals the specified product head. No automatic retries.\n\nAll ten XML files contain 25 unique identities, exactly one record per identity, zero failure/error/skipped records and zero retry/rerun/flaky records: 250 first-attempt passes. Every case passes ten of ten.\n\n| Native XML | Cases | First-attempt passes | Failures/errors/skips |\n|---|---:|---:|---|\n'
for row in runrows:text+=f"| {row['file']} | 25 | 25 | 0/0/0 |\n"
text+='\n| Suite | Case | Passing native attempts |\n|---|---|---:|\n'
for (suite,case),n in sorted(allcases.items()):text+=f'| {suite} | {case} | {n}/10 |\n'
text+='\nPrior `red-01.xml` uses the identical helper and reverted nested correction, and records 12/12 failures on callback order. `provenance.json` compares both production inputs against git commits and the helper against that recorded input. Only one reverted execution is claimed, followed by the ten corrected full-package executions requested by the continuation. No additional nine-run red series or independent code review is claimed.\n'
(r/'first-attempt-ledger.md').write_text(text); (r/'first-attempt-ledger.json').write_text(json.dumps(runrows,indent=2)); (r/'ten-runs.json').write_text(json.dumps(runrows,indent=2)); print('250/250 first-attempt passes; each case 10/10')
