from pathlib import Path
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hashlib,json,os,queue,subprocess,tempfile,threading,time
root=Path(__file__).resolve().parent
cp=(root/'consumer-2.1.32-classpath.txt').read_text().strip()
body=bytes((i*31+7)%256 for i in range(4096)); expected='OK 4096 '+hashlib.sha256(body).hexdigest()
events=queue.Queue(); first=threading.Event(); second=threading.Event(); lock=threading.Lock()
state={'gets':0,'inFlight':0,'maxInFlight':0}; trace=[]
class Handler(BaseHTTPRequestHandler):
 def log_message(self,*args): pass
 def do_HEAD(self):
  with lock: trace.append('HEAD')
  events.put('HEAD'); self.send_response(200); self.send_header('Content-Length',str(len(body))); self.end_headers()
 def do_GET(self):
  with lock:
   state['gets']+=1; n=state['gets']; state['inFlight']+=1; state['maxInFlight']=max(state['maxInFlight'],state['inFlight']); trace.append('GET '+str(n))
  events.put('GET '+str(n))
  try:
   if n==1:
    if not first.wait(60): raise AssertionError('First response was never released')
    self.send_response(500); self.send_header('Content-Length','0');self.end_headers()
   else:
    if n==2 and not second.wait(60): raise AssertionError('Second response was never released')
    self.send_response(200);self.send_header('Content-Length',str(len(body))); self.end_headers(); self.wfile.write(body)
  finally:
   with lock:state['inFlight']-=1
server=ThreadingHTTPServer(('127.0.0.1',0),Handler); thread=threading.Thread(target=server.serve_forever);thread.start()
processes=[];outputs={};result={}
def event():
 value=events.get(timeout=60);print('SERVER',value,flush=True);return value
def start(name,directory):
 out=(root/('shared-'+name+'.log')).open('w');p=subprocess.Popen(['java','-cp',str(root/'probe-classes')+os.pathsep+cp,'SharedDownloadCaller',str(directory/'cache'),'http://127.0.0.1:'+str(server.server_port)+'/artifact'],stdout=out,stderr=subprocess.STDOUT);processes.append((name,p,out));print('CHILD',name,p.pid,flush=True)
try:
 with tempfile.TemporaryDirectory(prefix='cpub3-shared-') as temp:
  directory=Path(temp)
  try:
   start('A',directory);assert event()=='GET 1'
   start('B',directory);assert event()=='HEAD'
   first.set();value=event()
   while value=='HEAD':value=event()
   assert value=='GET 2'
   while not events.empty():events.get_nowait()
   start('C',directory);assert event()=='HEAD','C must wait for B rather than start another download'
   second.set()
   for name,p,out in processes:
    code=p.wait(timeout=120);out.close();text=(root/('shared-'+name+'.log')).read_text();outputs[name]={'exitCode':code,'output':text};print(name,code,text,flush=True)
   assert outputs['A']['exitCode']!=0 and '500' in outputs['A']['output'],outputs
   for name in ['B','C']:assert outputs[name]['exitCode']==0 and outputs[name]['output'].strip()==expected,outputs[name]
   assert state['gets']==2 and state['maxInFlight']==1,state
   result={'result':'PASS','firstAttempt':True,'state':state,'outputs':outputs,'trace':trace,'expected':expected};print('PASS shared-download after a failed first owner',flush=True)
  finally:
   first.set();second.set()
   for name,p,out in processes:
    if p.poll() is None:
     p.terminate()
     try:p.wait(timeout=10)
     except subprocess.TimeoutExpired:p.kill();p.wait(timeout=10)
    out.close()
finally:
 server.shutdown();server.server_close();thread.join(timeout=10)
 (root/'shared-download-result.json').write_text(json.dumps(result,indent=2))
