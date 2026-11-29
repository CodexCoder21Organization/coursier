import json,pathlib
root=pathlib.Path(__file__).resolve().parent
rows=json.loads((root/'jars/class-comparison.json').read_text())
commit=lambda h:f'https://github.com/CodexCoder21Organization/coursier/commit/{h}'
refs={
 'notfound':commit('de0d81e1b7bde015a0c239c201f2e62ccf40d92c'),
 'canonical':commit('519bb1d0c38072871d9634e1fbcf26756287bbc2'),
 'locks':commit('4d5a7d3d0176fbadb65f86a80ab958a37c995a6f'),
 'retry':commit('690a4a6518b1f8a6cdcc41634c6e702fb7f634dc'),
 'allocation':commit('9eeaf7bae3fc18affe70e9dedc4f50f424297b11'),
 'buffer':commit('f7ac8c67dbe757d9129cfa453a37f2867bd1272d'),
 'framing':commit('3788263afb4b8977cfd5ebc2a557de566e0c801c'),
 'encoding':commit('119e39d993a0e5f96a489c9e9eddcd0e0acf9a4a')}
lines=['# Published cache JAR comparison','',
'OBSERVED — Downloaded both binary and source JARs directly from kotlin.directory. URLs, sizes and SHA-256 values are in jars/downloads.json. All 181 class names in the union are inventoried with binary sizes/hashes in jars/class-comparison.json. 132 classes are byte-identical; 49 differ, including five classes added in 2.1.31. There are no removed classes.',
'',
'OBSERVED — javap -c -p -s was run on every class in each JAR, not merely the classes selected from source history. Raw output is saved by version and class and as complete listings. Of the 49 different binaries, 34 have identical javap signatures/descriptors/instructions; their differences lie outside that view (class metadata/debug attributes). Fifteen have different javap output. Normalized diffs remove only constant-pool reference numbers and whitespace; method descriptors, symbolic comments, offsets and instructions remain.',
'',
'OBSERVED — Every one of the 44 source files in the 2.1.31 sources JAR exactly matches released main 1425cfa23949c92149694074db704b5c4004ff8e. Of 43 old source files (42 Scala, one Java), 42 exactly match candidate b97ac6a1595b5439be28539d47cbd1f00f2e88b1; CacheUrl.scala has two Option instead of Some expressions and formatting differences. This verifies the source comparison but does not identify the source commit of the old binary.',
'',
'## Per-class attribution','',
'INFERRED — The following commits explain source and instruction changes. For classes with identical javap, attribution is to the source-file change that moved generated metadata, not a claim of an additional behavior change. Compiler-generated call sites in otherwise unchanged MockCache source change because the NotFound constructor gains its default third argument. The complete original and normalized diffs let reviewers check these attributions.',
'',
'| Class | Binary bytes 2.1.30 → 2.1.31 | javap | Known change |','|---|---:|---|---|']
for r in rows:
 if r['identical']:continue
 n=r['name'];short=n.removesuffix('.class').replace('/','.')
 if '/ArtifactError' in n or '/MockCache' in n:
  explanation=f'NotFound cause/default constructor argument: {refs["notfound"]}'
 elif '/CacheLocks' in n:
  explanation=f'Canonical destination coordination: {refs["canonical"]}; retained lock files: {refs["locks"]}'
 elif '/CacheUrl' in n:
  explanation=f'Response-length/range validation and formatting: {refs["framing"]}; old Option expressions have no identified source commit (finding below)'
 elif '/FileCache' in n:
  explanation=f'Forward instance retry settings: {refs["retry"]}'
 elif '/GzipInputStream' in n:
  explanation=f'Complete gzip member/layer decoding: {refs["encoding"]}'
 elif '/Downloader' in n:
  if any(s in n for s in ('$ResponseInputStream','$DeflateInputStream','$DecodingInputStream')):
   explanation=f'Response framing/decoding: {refs["framing"]}; full encoding layers: {refs["encoding"]}'
  else:
   explanation='; '.join(f'{k}: {refs[k]}' for k in ('notfound','canonical','allocation','buffer','framing','encoding'))
 else:raise AssertionError(n)
 lines.append(f'| `{short}` | {r["old_size"] or "absent"} → {r["new_size"]} | {"identical" if r["javap_equal"] else "differs"} | {explanation} |')
lines += ['', '## Unexplained provenance finding', '',
'OBSERVED — CacheUrl$ in the old binary invokes scala.Option.apply at both factory-return conversions; the new binary constructs scala.Some there. The old sources agree with the old binary. git log --all -G finds the original handler-discovery introduction and custom-factory introduction, but no recorded change that supplies the published old Option state. The framing commit preserves the existing Some expression and does not introduce that difference. No exact old release source commit is established.',
'',
'INFERRED — The additional handler regression is explained by releasing current tracked Some code after a previously published Option state whose provenance is unknown. All other javap differences map to the known source/constructor changes above; no second unexplained instruction change was found in this cache JAR. This is a cache-module comparison only, not a claim about every module in the 47-coordinate release. Nothing outside CacheUrl is changed by this lane.', '']
(root/'jar-comparison.md').write_text('\n'.join(lines))
print('Wrote per-class report for',sum(not r['identical'] for r in rows),'classes')
