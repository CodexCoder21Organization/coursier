from pathlib import Path
import xml.etree.ElementTree as ET
import json
records=Path(__file__).resolve().parent
allrows=[]
for phase in ('red','green'):
    percase={}
    for n in range(1,11):
        path=records/('%s-%02d.xml'%(phase,n))
        root=ET.parse(path).getroot()
        cases=root.findall('.//testcase')
        assert len(cases)==12,(path,len(cases))
        names=[c.attrib['name'] for c in cases]
        assert len(set(names))==12,(path,names)
        assert not root.findall('.//skipped'),path
        assert not any(any(w in c.tag.lower() for w in ('retry','rerun','flaky')) for c in root.iter()),path
        for c in cases:
            failure=c.find('failure')
            error=c.find('error')
            assert error is None,(path,c.attrib)
            text='' if failure is None else ' '.join([failure.attrib.get('message',''),''.join(failure.itertext())])
            overlap=failure is not None and 'Expected PARENT_ENTERED' in text and 'CHILD_ENTERED' in text and 'PARENT_LEFT' in text
            entry=percase.setdefault(c.attrib['name'],{'executions':0,'failed':0,'overlap':0,'seconds':[]})
            entry['executions']+=1
            entry['failed']+=failure is not None
            entry['overlap']+=overlap
            entry['seconds'].append(float(c.attrib.get('time','0')))
    for name,row in percase.items():
        assert row['executions']==10,(name,row)
        if phase=='red': assert row['overlap']>=9,(name,row)
        else: assert row['failed']==0,(name,row)
        allrows.append({'phase':phase,'case':name,**row})
(records/'attempt-counts.json').write_text(json.dumps(allrows,indent=2)+'\n')
lines=['Native Mill XML records; each case occurs once per execution; no retry/rerun/flaky/skipped/error nodes.','']
for row in allrows:
    lines.append('%s | %s | %d first attempts | %d failed | %d overlap failures | max %.3fs'%(row['phase'],row['case'],row['executions'],row['failed'],row['overlap'],max(row['seconds'])))
(records/'attempt-counts.txt').write_text('\n'.join(lines)+'\n')
print('\n'.join(lines))
