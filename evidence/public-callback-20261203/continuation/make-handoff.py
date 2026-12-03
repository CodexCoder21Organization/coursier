from pathlib import Path
import subprocess,datetime,sys,xml.etree.ElementTree as ET,json
mode=sys.argv[1]; rec=Path('records'); repo=Path('workspace/coursier'); now=datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m-%d %H:%M:%S UTC'); prefix='https://github.com/CodexCoder21Organization/coursier/'; pr=prefix+'pull/12'
refs=['fix/retain-structure-lock-coordination-20261202','wip/hfsweep-public-callback-helper-20261203','wip/hfsweep-public-callback-evidence-20261203','wip/hfsweep-structure-compatibility-evidence-20261203','wip/hfsweep-structure-reentry-evidence-20261203','wip/hfsweep-structure-lock-evidence-20261202','main']
raw=subprocess.check_output(['git','ls-remote','origin']+['refs/heads/'+r for r in refs],cwd=repo,text=True); (rec/'remote-heads-final.txt').write_text(raw); heads={line.split()[1].removeprefix('refs/heads/'):line.split()[0] for line in raw.splitlines()}; completed=[]
for f in sorted(rec.glob('green-*.xml')):
 t=ET.parse(f); cases=t.findall('.//testcase'); assert len(cases)==25; assert not any(c.find(x) is not None for c in cases for x in ['failure','error','skipped']);completed.append(int(f.stem.split('-')[1]))
ready=mode=='PR_READY'; n=len(completed)
if ready:
 assert n==10
 assert (rec/'watchman.exit').read_text().strip()=='0'
old=(rec/'handoff-start.txt').read_text(); old=old[old.index('# Finish public callback'):]
title='Independently review the public callback helper and Coursier ownership correction' if ready else 'Finish remote check dispatch for Coursier, then independently review it'
text=f'''# {title}

**RE-VERIFY: {now}.** Focused continuation of {pr}. Fresh recursive checkouts, git fetch/rebase, remote branch tips, native XML records and exact source hashes were verified. Re-check the pull request state/head/checks and effective main rules before acting. The latest supplied continuation requires ten corrected full paths-package executions; older broader campaign tables below remain dated historical snapshots.

## Current outcome

The supplied helper patch is committed at {prefix}commit/744dddac608e7b3f6571ee023a246467b0100d30 and pushed on its checkpoint branch. It changes only StructureLockReentryProbe.java from product head 4a86d9c89328cd1de50687ed1f108a214f4279c8. Production CachePath.java remains byte-for-byte equal to that head in both testing checkouts. The helper SHA-256 matches the previous reverted native input exactly.

{n} of ten corrected native package executions are complete: runs {', '.join(map(str,completed))}. Each completed XML has all 25 cases exactly once, zero failures/errors/skips and no retry/rerun/flaky records; {n*25} first-attempt passes so far. {'All 25 cases pass ten of ten; the product pull request carries the helper and build-watchman exited GREEN without a merge flag.' if ready else 'The product pull request carries the verified helper. Build-watchman found a new check suite with zero dispatched runs. The webhook receiver was warmed and exactly one dispatch request submitted; remote confirmation remains pending, so this continuation reports PARTIAL.'}

The exact same helper with the nested-request correction reverted records twelve of twelve failures on callback event order: child entered and left before parent left. The red XML and complete stacks are preserved. Git-object and SHA-256 comparisons verify the reverted production input, corrected production input and identical helper; no reverted production copy was carried into the corrected checkout. Only the one recorded reverted execution is claimed; this continuation does not claim an additional nine-run reverted series.

Every rewritten assertion is listed before and after at {prefix}blob/wip/hfsweep-public-callback-evidence-20261203/evidence/public-callback-20261203/assertions.md . All twelve scenarios remain, each with eight handovers. READY, nested/recovered results, exact exception identity, unexpected failure rejection, post-release callback entry, successful child exit and existing cleanup bounds remain. The old private-file BLOCKED reply becomes exact order of five test-owned events after both callbacks finish. No new public API/hook, private coordination-file access, silence verdict, sleep, test retry, reduced iteration count or raised limit was added.

Current records: {prefix}tree/wip/hfsweep-public-callback-evidence-20261203/evidence/public-callback-20261203/continuation . The native command is `localjvm ./mill --no-server 'cache.jvm[2.13.16].test.testOnly' 'coursier.paths.*'` with Java21 and the repository's Java8 target. Two isolated fresh checkouts split independent executions under the same existing shared wrapper. After native run2 exited0, its original serial scheduling driver was stopped; no native test was interrupted or retried for that scheduling change.

| Branch | Remote head SHA | Pull request | Honest state |
|---|---|---|---|
'''
for ref in refs:
 state=('OPEN; helper adopted and native ten-run gate complete; watcher GREEN' if ready else 'OPEN; helper adopted; all ten native runs complete; remote dispatch confirmation pending') if ref==refs[0] else 'Committed helper checkpoint; same source used for corrected native runs' if ref==refs[1] else 'Current native proof, XML/attempt records and source provenance' if ref==refs[2] else 'Default branch; ownership correction not merged' if ref=='main' else 'Preserved earlier evidence'
 text+=f'| {prefix}tree/{ref} | {heads[ref]} | {pr if ref==refs[0] else "no product PR"} | {state} |\n'
text+='''
## Remaining steps

'''+('Independently review the focused pull request, then decide its landing. Re-verify and resume the preserved broader facade metadata/service correctness campaign separately. This continuation did not review its own change.' if ready else 'Verify fresh dispatch and green checks for check suite127190148889 with build-watchman, without a merge flag. The receiver was warmed and one rerequest submitted; do not repeat it blindly. No native reruns or source edits are needed: every case already passed ten of ten. Then obtain independent review through the coordinating session.')+'''

Publication, deployment, restart and disk-space work remains skipped by the current scope. No merge, approval, enqueue, artifact publication, production change or PR close occurred. The claim is retained for the coordinating session to release.

Operational friction: authenticated GitHub REST reached the shared allowance; public effective rules returned `[]` and GraphQL supplied PR state/checks. One handoff body update returned a 30-second updateHandoff invocation timeout; a subsequent report upload returned a handoff container-start failure. Exact errors are preserved in the evidence challenge record; no timeout was raised and no production recovery action was performed. Final update/get results are recorded with the result.

## Preserved earlier snapshots and decisions (verbatim)

'''+old
(rec/'handoff-final-body.md').write_text(text); (rec/'handoff-final-title.txt').write_text(title); print(mode,n,completed)
