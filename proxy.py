import http.server,urllib.request,socketserver,threading,time
n=[0,0]; L=threading.Lock(); t0=time.time()
class H(http.server.BaseHTTPRequestHandler):
    protocol_version='HTTP/1.1'
    def log_message(s,*a): pass
    def do_GET(s):
        try:
            r=urllib.request.urlopen(urllib.request.Request('http://localhost:4799'+s.path)); c=r.status
        except urllib.error.HTTPError as e: r=e; c=e.code
        b=r.read()
        if 'clips/thumb' in s.path:
            with L: n[0]+=1; n[1]+=len(b)
        s.send_response(c)
        for k in('Content-Type','Cache-Control'):
            if r.headers.get(k): s.send_header(k,r.headers[k])
        s.send_header('Content-Length',str(len(b))); s.end_headers(); s.wfile.write(b)
class T(socketserver.ThreadingMixIn,http.server.HTTPServer): daemon_threads=True
def say():
    while 1: time.sleep(3); print(int(time.time()-t0),'vignettes',n[0],n[1]>>20,'Mo',flush=True)
threading.Thread(target=say,daemon=True).start(); T(('',4800),H).serve_forever()
