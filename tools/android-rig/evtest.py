import struct,os,time,select,fcntl,glob
fds={}
for p in sorted(glob.glob('/dev/input/event*')):
    f=os.open(p,os.O_RDONLY|os.O_NONBLOCK); b=bytearray(80); fcntl.ioctl(f,0x80504506,b); print('DEV',p,bytes(b).split(b'\0')[0].decode(),flush=True)
    k=bytearray(8); fcntl.ioctl(f,0x80084523,k); 
    if k[4]&0x80 or any(k):
        for ax in (0x2f,0x35,0x36,0x37,0x39):
            a=bytearray(24); fcntl.ioctl(f,0x80184540+ax,a); print('  abs',hex(ax),struct.unpack('6i',a)[1:3])
    fds[f]=p[-1]
print('READY',flush=True); end=time.time()+8
while time.time()<end:
    for f in select.select(list(fds),[],[],1)[0]:
        d=os.read(f,24*64)
        for i in range(0,len(d),24):
            _,_,t,c,v=struct.unpack('qqHHi',d[i:i+24]); print('EV',fds[f],t,hex(c),v,flush=True)
