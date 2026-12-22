/* SMP memory-coherence stress for UML. Each test runs a few seconds. */
#define _GNU_SOURCE
#include <pthread.h>
#include <sched.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <linux/futex.h>
#include <time.h>
#include <setjmp.h>
#include <signal.h>
#include <unistd.h>
#include <errno.h>
#include <fcntl.h>
static double now(void){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return t.tv_sec+t.tv_nsec/1e9;}
static double SECS=3; static _Atomic int stop; static int fails;
static void res(const char*n,long bad,long loops){printf("%s %s (%ld rounds, %ld bad)\n",bad||!loops?"FAIL":"PASS",n,loops,bad);fflush(stdout);if(bad||!loops)fails++;}
/* 1: a sibling thread keeps writing while we fork: the child's copy must be frozen */
static volatile long *cow; 
static void*writer(void*a){long i=0;while(!stop){cow[0]=++i;for(int p=1;p<16;p++)cow[p*512]=i;}return 0;}
static void t_fork(void){pthread_t t;long n=0,bad=0;stop=0;cow=mmap(0,65536,3,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);pthread_create(&t,0,writer,0);double e=now()+SECS;
 while(now()<e){pid_t p=fork();if(!p){long s[16];for(int k=0;k<16;k++)s[k]=cow[k*512];for(int r=0;r<20;r++){sched_yield();for(int k=0;k<16;k++)if(cow[k*512]!=s[k])_exit(1);}_exit(0);}int st;waitpid(p,&st,0);bad+=st!=0;n++;}
 stop=1;pthread_join(t,0);res("fork-cow-coherence",bad,n);}
/* 2: fresh anonymous pages must read as zero although siblings scribble on pages being unmapped */
static _Atomic(char*) vict; static _Atomic long segv_ok;
static void*zeroer(void*a){long*bad=a;while(!stop){char*m=mmap(0,32768,3,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);for(int i=0;i<32768;i+=64)if(m[i])(*bad)++;memset(m,0xa5,32768);munmap(m,32768);}return 0;}
static void*rdr(void*a){int fd=open("/dev/zero",O_RDONLY);while(!stop){char*v=vict;if(v)for(int i=0;i<8;i++)if(read(fd,v+i*4096,4096)<0&&errno!=EFAULT)*(long*)a+=1;}close(fd);return 0;}
static void*fillr(void*a){int fd=open("/proc/self/exe",O_RDONLY);while(!stop){char*v=vict;if(v)if(pread(fd,v,32768,0)<0&&errno!=EFAULT)*(long*)a+=1;}close(fd);return 0;}
static void t_unmap(void){pthread_t t[4];long bad=0,n=0;stop=0;pthread_create(t,0,zeroer,&bad);pthread_create(t+1,0,zeroer,&bad);pthread_create(t+2,0,rdr,&bad);pthread_create(t+3,0,fillr,&bad);
 char*m=mmap(0,32768,0,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);double e=now()+SECS;while(now()<e){mmap(m,32768,3,MAP_PRIVATE|MAP_ANONYMOUS|MAP_FIXED,-1,0);vict=m;for(int i=0;i<8;i++)m[i*4096]=1;madvise(m,32768,MADV_DONTNEED);mprotect(m,32768,0);n++;}
 stop=1;for(int i=0;i<4;i++)pthread_join(t[i],0);res("unmap-reuse",bad,n);}
/* 3: mprotect(READ) must stop writers before it returns */
static char*pp; static volatile long *cnt; 
#include <setjmp.h>
#include <signal.h>
static __thread sigjmp_buf J;
static void onsegv(int s){siglongjmp(J,1);}
static void*pw(void*a){volatile long i=0;while(!stop){if(!sigsetjmp(J,1))for(;;){if(stop)break;*(volatile long*)pp=++i;}else sched_yield();}return 0;}
static void t_prot(void){struct sigaction sa={.sa_handler=onsegv};sigaction(SIGSEGV,&sa,0);sigaction(SIGBUS,&sa,0);pthread_t t[2];long bad=0,n=0;stop=0;pp=mmap(0,4096,3,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);pthread_create(t,0,pw,0);pthread_create(t+1,0,pw,0);double e=now()+SECS;
 while(now()<e){mprotect(pp,4096,PROT_READ);long v=*(volatile long*)pp;for(int i=0;i<30;i++){sched_yield();if(*(volatile long*)pp!=v){bad++;break;}}mprotect(pp,4096,3);usleep(200);n++;}
 stop=1;pthread_join(t[0],0);pthread_join(t[1],0);signal(SIGSEGV,SIG_DFL);res("mprotect-shootdown",bad,n);}
/* 4: futex ops vs. user atomics, lost wakeups */
static pthread_mutex_t mu=PTHREAD_MUTEX_INITIALIZER; static pthread_cond_t cv=PTHREAD_COND_INITIALIZER; static long shared_n; static uint32_t fx,dummy; static _Atomic long added;
static void*lk(void*a){for(int i=0;i<20000;i++){pthread_mutex_lock(&mu);shared_n++;pthread_mutex_unlock(&mu);}return 0;}
static void*wop(void*a){while(!stop){syscall(SYS_futex,&dummy,FUTEX_WAKE_OP_PRIVATE,1,1,&fx,FUTEX_OP(FUTEX_OP_ADD,1,FUTEX_OP_CMP_EQ,0));added++;}return 0;}
static void*aop(void*a){while(!stop){for(int i=0;i<50;i++)__atomic_fetch_add(&fx,1,__ATOMIC_SEQ_CST);added+=50;}return 0;}
static void t_futex(void){pthread_t t[4];for(int i=0;i<4;i++)pthread_create(t+i,0,lk,0);for(int i=0;i<4;i++)pthread_join(t[i],0);res("mutex-count",shared_n-80000,1);
 stop=0;fx=0;pthread_create(t,0,wop,0);pthread_create(t+1,0,wop,0);pthread_create(t+2,0,aop,0);pthread_create(t+3,0,aop,0);usleep(SECS*1e6);stop=1;for(int i=0;i<4;i++)pthread_join(t[i],0);res("futex-op-atomic",(long)(added-(long)fx),added);}
/* same across processes (truly parallel user space) */
static void t_xproc(void){uint32_t*s=mmap(0,4096,3,MAP_SHARED|MAP_ANONYMOUS,-1,0);for(int i=0;i<4;i++)if(!fork()){for(int k=0;k<100000;k++){if(i<2)__atomic_fetch_add(s,1,__ATOMIC_SEQ_CST);else if(k<20000)syscall(SYS_futex,s+8,FUTEX_WAKE_OP,1,1,s,FUTEX_OP(FUTEX_OP_ADD,1,FUTEX_OP_CMP_EQ,0));}_exit(0);}while(wait(0)>0);res("shared-futex-atomic",(long)*s-240000,1);}
/* 5: pipe ping-pong between processes: IPI wakeups must not stall */
static void t_pipe(void){int a[2],b[2];pipe(a);pipe(b);char c=0;if(!fork()){close(a[1]);close(b[0]);while(read(a[0],&c,1)==1)write(b[1],&c,1);_exit(0);}close(a[0]);close(b[1]);double t0=now(),mx=0;long n=0;while(now()<t0+SECS){double s=now();write(a[1],&c,1);read(b[0],&c,1);s=now()-s;if(s>mx)mx=s;n++;}close(a[1]);wait(0);printf("  ping-pong avg %.1f us, worst %.1f ms\n",SECS*1e6/n,mx*1e3);res("ipi-wakeup",mx>1,n);}
/* 6: throughput: N busy processes / threads */
static double burn(void){volatile double x=1;double t=now();for(long i=0;i<60000000;i++)x=x*1.0000001+1e-9;return now()-t;}
static void*bt(void*a){burn();return 0;}
static void t_scale(int n){double t=now();for(int i=0;i<n;i++)if(!fork()){burn();_exit(0);}while(wait(0)>0);double p=now()-t;pthread_t h[8];t=now();for(int i=0;i<n;i++)pthread_create(h+i,0,bt,0);for(int i=0;i<n;i++)pthread_join(h[i],0);double q=now()-t;double one=burn();printf("  %d x work: one %.2fs, processes %.2fs, threads of one process %.2fs\n",n,one,p,q);}
/* 7: exit while siblings run */
static void*spin(void*a){for(;;)if(a)sched_yield();return 0;}
static void t_exit(void){long n=0,bad=0;double e=now()+SECS;while(now()<e){pid_t p=fork();if(!p){pthread_t t;for(long i=0;i<3;i++)pthread_create(&t,0,spin,(void*)i);usleep(500);if(n&1)*(volatile int*)0=0;_exit(3);}int st=0;waitpid(p,&st,0);if(n&1?!WIFSIGNALED(st):WEXITSTATUS(st)!=3)bad++;n++;}res("exit-with-running-threads",bad,n);}
int main(int c,char**v){if(c>1)SECS=atof(v[1]);printf("cpus %ld\n",sysconf(_SC_NPROCESSORS_ONLN));fflush(stdout);t_fork();t_unmap();t_prot();t_futex();t_xproc();t_pipe();t_exit();t_scale(3);printf("SMPTEST %s\n",fails?"FAILED":"ALL PASS");return fails;}
