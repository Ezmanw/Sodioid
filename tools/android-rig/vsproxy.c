/* vsproxy <vsock socket>: TCP 127.0.0.1:15555 -> guest vsock 5555 (test rig only) */
#include "vsock_core.h"
#include <stdio.h>
#include <pthread.h>
#include <unistd.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <sys/socket.h>
static void say(const char*m){puts(m);fflush(stdout);}
struct p{int a,b;}; 
static void*cp(void*x){struct p*p=x;char b[65536];ssize_t n;while((n=read(p->a,b,sizeof b))>0)for(ssize_t o=0,k;o<n;o+=k)if((k=write(p->b,b+o,n-o))<=0)goto e;e:shutdown(p->a,2);shutdown(p->b,2);return 0;}
int main(int c,char**v){signal(13,(void*)1);vsock_start(v[1],say);int l=socket(AF_INET,SOCK_STREAM,0),o=1;setsockopt(l,1,2,&o,4);struct sockaddr_in a={AF_INET,htons(15555),{inet_addr("127.0.0.1")}};bind(l,(void*)&a,sizeof a);listen(l,9);for(;;){int s=accept(l,0,0),g=vsock_connect(5555);if(g<0){close(s);continue;}struct p*x=malloc(sizeof*x*2);x[0]=(struct p){s,g};x[1]=(struct p){g,s};pthread_t t;pthread_create(&t,0,cp,x);pthread_create(&t,0,cp,x+1);}}
