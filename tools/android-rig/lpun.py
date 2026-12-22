import struct,sys,os
f=open(sys.argv[1],'rb'); out=sys.argv[2]; os.makedirs(out,exist_ok=True)
f.seek(12288); h=f.read(1<<18); assert struct.unpack_from('<I',h)[0]==0x414C5030
hs,=struct.unpack_from('<I',h,8); t=[struct.unpack_from('<III',h,80+12*i) for i in range(4)]
for i in range(t[0][1]):
    o=hs+t[0][0]+i*t[0][2]; name=h[o:o+36].split(b'\0')[0].decode(); a,fe,ne,g=struct.unpack_from('<4I',h,o+36)
    if not ne: continue
    with open(f'{out}/{name}.img','wb') as w:
        for e in range(fe,fe+ne):
            n,tt,td,ts=struct.unpack_from('<QIQI',h,hs+t[1][0]+e*t[1][2])
            if tt==0:
                f.seek(td*512); left=n*512
                while left: b=f.read(min(left,1<<24)); w.write(b); left-=len(b)
            else: w.seek(n*512,1); w.truncate()
    print(name,os.path.getsize(f'{out}/{name}.img')>>20,'MiB')
