#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <arpa/inet.h>
#include <sys/socket.h>
int main(void){
    #include "proto.h"`nint port = PORT_RDMFI;
    int fd=socket(AF_INET,SOCK_DGRAM,0);
    struct sockaddr_in a; memset(&a,0,sizeof a);
    a.sin_family=AF_INET; a.sin_port=htons(port); a.sin_addr.s_addr=INADDR_ANY;
    if(bind(fd,(struct sockaddr*)&a,sizeof a)<0){perror("bind");return 1;}
    char buf[2048];
    for(;;){
        ssize_t n=recv(fd,buf,sizeof buf-1,0);
        if(n<=0) continue;
        buf[n]=0;
        for(ssize_t i=0;i<n;i++) if(buf[i]<32&&buf[i]!='\n') buf[i]='.';
        fputs(buf,stdout); fputc('\n',stdout); fflush(stdout);
    }
}
