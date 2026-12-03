/* 临时验证器：抓 127.0.0.1:9009 上的控制类包（MOVED / NAME），12 秒后退出 */
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <time.h>

int main(void)
{
    int s = socket(AF_INET, SOCK_DGRAM, 0);
    struct sockaddr_in a;
    memset(&a, 0, sizeof(a));
    a.sin_family = AF_INET;
    a.sin_port = htons(9009);
    a.sin_addr.s_addr = inet_addr("127.0.0.1");
    if (bind(s, (void *)&a, sizeof(a))) { printf("bind fail\n"); return 1; }
    time_t t0 = time(0);
    while (time(0) - t0 < 12) {
        char b[300];
        struct sockaddr_in f;
        socklen_t fl = sizeof(f);
        ssize_t n = recvfrom(s, b, sizeof(b) - 1, 0, (void *)&f, &fl);
        if (n <= 0) continue;
        b[n] = 0;
        if (!strncmp(b, "MOVED", 5) || !strncmp(b, "NAME", 4) || strstr(b, "MOVED"))
            printf("%s\n", b);
    }
    fflush(stdout);
    return 0;
}
