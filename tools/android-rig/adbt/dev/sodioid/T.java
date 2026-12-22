package dev.sodioid; import java.util.*;
public class T{public static void main(String[] a)throws Exception{long end=System.currentTimeMillis()+Long.parseLong(a[0])*1000;while(true){try{System.out.println("id: "+Adb.shell("id; uname -a; nproc"));break;}catch(Exception e){if(System.currentTimeMillis()>end){System.out.println("gave up: "+e);System.exit(1);}Thread.sleep(3000);}}
String q=Adb.quote("/data/local/tmp/it's a \"te$t\".bin");byte[] d=new byte[3000001];new Random(1).nextBytes(d);
try(Adb.Stream s=Adb.get().exec("head -c "+d.length+" > "+q+" && echo __ok")){for(int i=0;i<d.length;i+=65536){int n=Math.min(65536,d.length-i);s.write(Arrays.copyOfRange(d,i,i+n),n);}byte[] r=new byte[64];int n=s.in.read(r);System.out.println("upload: "+new String(r,0,Math.max(n,0)).trim());}
java.io.ByteArrayOutputStream o=new java.io.ByteArrayOutputStream();try(Adb.Stream s=Adb.get().exec("cat "+q)){byte[] b=new byte[50000];for(int n;(n=s.in.read(b))>0;)o.write(b,0,n);}System.out.println("download same: "+Arrays.equals(o.toByteArray(),d));
System.out.println(Adb.shell("cd /data/local/tmp && find . -mindepth 1 -maxdepth 1 -exec stat -L -c '%F|%s|%Y|%n' {} +"));
Thread[] t=new Thread[6];int[] ok={0};for(int i=0;i<6;i++){int k=i;t[i]=new Thread(()->{try{for(int j=0;j<10;j++)if(Adb.shell("echo x"+k+"y"+j).equals("x"+k+"y"+j))synchronized(ok){ok[0]++;}}catch(Exception e){System.out.println(e);}});t[i].start();}for(Thread x:t)x.join();System.out.println("parallel commands: "+ok[0]+"/60");
System.out.println("missing cmd: "+Adb.shell("nonexistent_cmd"));Adb.shell("rm "+q);System.exit(0);}}
