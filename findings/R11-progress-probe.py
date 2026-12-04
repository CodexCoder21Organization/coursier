import concurrent.futures, io, json, os, pathlib, socket, subprocess, sys, tempfile, time, zipfile
classpath=sys.argv[1]
jar=io.BytesIO()
with zipfile.ZipFile(jar,'w') as z:
    z.writestr('bootstrap-download-payload.txt','complete downloaded body')
body=jar.getvalue()
server=socket.socket()
server.bind(('127.0.0.1',0)); server.listen(1); server.settimeout(20)
port=server.getsockname()[1]

def serve():
    with server.accept()[0] as conn:
        conn.settimeout(20)
        request=b''
        while b'\r\n\r\n' not in request:
            piece=conn.recv(4096)
            if not piece: raise AssertionError('request headers ended early')
            request+=piece
        conn.sendall(f'HTTP/1.1 200 OK\r\nContent-Length: {len(body)}\r\nConnection: close\r\n\r\n'.encode())
        started=time.monotonic()
        # A real paced response: each pause is shorter than the one-second
        # inactivity bound, and the whole transfer takes more than two seconds.
        chunks=[body[i:i+10] for i in range(0,len(body),10)]
        for piece in chunks:
            conn.sendall(piece)
            time.sleep(0.15)
        return {'bytes_sent':len(body),'seconds':time.monotonic()-started,'chunks':len(chunks)}

with tempfile.TemporaryDirectory(prefix='r11-progress-',dir=os.environ['TMPDIR']) as raw, concurrent.futures.ThreadPoolExecutor(max_workers=1) as pool:
    root=pathlib.Path(raw)
    resource=root/'resources/coursier/bootstrap/launcher'; resource.mkdir(parents=True)
    url=f'http://127.0.0.1:{port}/artifact.jar'
    (resource/'bootstrap-jar-urls').write_text(url)
    (resource/'bootstrap.properties').write_text('bootstrap.mainClass=coursier.bootstrap.launcher.BootstrapDownloadTarget\n')
    task=pool.submit(serve)
    try:
        java=os.environ.get('JAVA_HOME','/opt/java')+'/bin/java'
        command=[java,'-Xmx32m','-Dcoursier.bootstrap.connectTimeout=5000','-Dcoursier.bootstrap.readTimeout=1000',f'-Dcoursier.cache={root / "cache"}',f'-Duser.home={root / "home"}',f'-Djava.io.tmpdir={root}','-cp',str(root/'resources')+os.pathsep+classpath,'coursier.bootstrap.launcher.Launcher']
        run=subprocess.run(command,env={},stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,timeout=20)
        sent=task.result(timeout=20)
        print(json.dumps({'exit':run.returncode,'output':run.stdout.strip(),'server':sent,'read_inactivity_limit_ms':1000}))
        assert run.returncode==0, run.stdout
        assert run.stdout.strip()=='Downloaded 1 missing file(s) / 1\nBOOTSTRAP_DOWNLOAD_OK',run.stdout
        assert sent['seconds']>2
    finally: server.close()
