import http.server,functools,sys
class H(http.server.SimpleHTTPRequestHandler):
    def do_POST(self):
        n=int(self.headers.get('Content-Length') or 0);b=self.rfile.read(n)
        msg='RECU %d octets (%s)'%(len(b),self.headers.get('Content-Type','')[:40])
        print('UPLOAD',msg,flush=True)
        self.send_response(200);self.send_header('Content-Type','text/plain; charset=utf-8');self.send_header('Access-Control-Allow-Origin','*');self.end_headers();self.wfile.write(msg.encode())
http.server.ThreadingHTTPServer(('',8080),functools.partial(H,directory='www')).serve_forever()
