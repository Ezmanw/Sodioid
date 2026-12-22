import socket,threading,time
s=socket.socket(socket.AF_VSOCK,socket.SOCK_STREAM); s.bind((0xffffffff,7)); s.listen(8); print('cid',flush=True)
def h(c):
    c.sendall(b'OK')
    while True:
        d=c.recv(65536)
        if not d: break
        c.sendall(d)
    c.close()
def loop():
    while True: threading.Thread(target=h,args=(s.accept()[0],),daemon=True).start()
threading.Thread(target=loop,daemon=True).start(); time.sleep(12)
