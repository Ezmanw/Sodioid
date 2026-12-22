#include "vsock_core.h"
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <unistd.h>
#include <pthread.h>
#include <sys/socket.h>
#include <time.h>
static void say(const char*m){puts(m);fflush(stdout);}
static int F; static void*wr(void*a){char b[70000];long n=0;while(n<64<<20){for(int i=0;i<sizeof b;i++)b[i]=(n+i)*7>>3;ssize_t k=write(F,b,sizeof b);if(k<=0){printf("write fail\n");break;}n+=k;}return(void*)n;}
int main(int c,char**v){vsock_start(v[1],say);int fd;for(;;){usleep(200000);fd=vsock_connect(7);if(fd<0)continue;char h[3]={0};if(read(fd,h,2)==2&&!strcmp(h,"OK"))break;close(fd);}
puts("connected");int bad=vsock_connect(99);char x;printf("closed port reads %zd\n",read(bad,&x,1));
F=fd;pthread_t t;struct timespec a,b;clock_gettime(CLOCK_MONOTONIC,&a);pthread_create(&t,0,wr,0);char buf[50000];long n=0,e=0;ssize_t k;long total=((64<<20)+69999)/70000*70000L;while(n<total&&(k=read(fd,buf,sizeof buf))>0){for(int i=0;i<k;i++)e+=buf[i]!=(char)((n+i)*7>>3);n+=k;}
clock_gettime(CLOCK_MONOTONIC,&b);printf("echo %ld of %ld bytes, %ld wrong, %.0f MB/s\n",n,total,e,n/1e6/(b.tv_sec-a.tv_sec+(b.tv_nsec-a.tv_nsec)/1e9));close(fd);
int ok=0;for(int i=0;i<40;i++){int f=vsock_connect(7);char h[6]={0};if(read(f,h,2)==2){write(f,"hey",3);if(read(f,h,3)==3&&!memcmp(h,"hey",3))ok++;}close(f);usleep(2000);}printf("reconnects %d/40\n",ok);fflush(stdout);sleep(20);return 0;}
