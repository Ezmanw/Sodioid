import struct,sys,subprocess
def up(n,p): return (n+p-1)//p*p
def dec(b):
    if b[:4]==b'\x02\x21\x4c\x18': return subprocess.run(['lz4','-dc'],input=b,capture_output=True).stdout
    if b[:2]==b'\x1f\x8b': return subprocess.run(['gzip','-dc'],input=b,capture_output=True).stdout
    return b
kind,src,out=sys.argv[1:]
d=open(src,'rb').read()
if kind=='boot':
    ks,rs=struct.unpack_from('<II',d,8); o=4096+up(ks,4096); r=d[o:o+rs]
else:
    ver,ps,ka,ra,rs=struct.unpack_from('<5I',d,8); print('cmdline',d[28:28+2048].split(b'\0')[0].decode())
    ts,=struct.unpack_from('<I',d,28+2048); hs,ds=struct.unpack_from('<II',d,28+2048+4+16)
    r=d[up(hs,ps):up(hs,ps)+rs]
    tn,te,tsz,bc=struct.unpack_from('<4I',d,28+2048+4+16+4+4+8)
    o=up(hs,ps)+up(rs,ps)+up(ds,ps)+up(tn,ps); print('bootconfig',d[o:o+bc].decode(errors='replace'))
open(out,'wb').write(dec(r)); print(len(r),dec(r)[:6])
