import pathlib,difflib,json
root=pathlib.Path(__file__).resolve().parent/'jars'
def normalize(s):
 lines=[]
 for line in s.splitlines():
  left,sep,right=line.partition('//')
  out='';i=0
  while i<len(left):
   if left[i]=='#' and i+1<len(left) and left[i+1].isdigit():
    out+='#CP';i+=1
    while i<len(left) and left[i].isdigit():i+=1
   else:out+=left[i];i+=1
  lines.append(' '.join(out.split())+(' // '+right.strip() if sep else ''))
 return '\n'.join(lines)+'\n'
for row in json.loads((root/'class-comparison.json').read_text()):
 if row['javap_equal']:continue
 n=row['name'];a=root/'2.1.30'/(n+'.txt');b=root/'2.1.31'/(n+'.txt')
 x=normalize(a.read_text()) if a.exists() else '';y=normalize(b.read_text()) if b.exists() else ''
 p=root/'normalized-diffs'/(n+'.diff');p.parent.mkdir(parents=True,exist_ok=True);p.write_text(''.join(difflib.unified_diff(x.splitlines(True),y.splitlines(True),fromfile='2.1.30/'+n,tofile='2.1.31/'+n)))
