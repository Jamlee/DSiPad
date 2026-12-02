/* 排查用：列出 /dev/input/event* 的名字与 VID/PID，确认 ds4net 该不该认它 */
#include <stdio.h>
#include <fcntl.h>
#include <unistd.h>
#include <string.h>
#include <sys/ioctl.h>
#include <linux/input.h>

int main(void)
{
    for (int i = 0; i < 32; i++) {
        char p[64];
        snprintf(p, sizeof(p), "/dev/input/event%d", i);
        int fd = open(p, O_RDONLY | O_NONBLOCK);
        if (fd < 0) continue;
        char nm[128];
        memset(nm, 0, sizeof(nm));
        int r = ioctl(fd, EVIOCGNAME(sizeof(nm) - 1), nm);
        struct input_id id;
        memset(&id, 0, sizeof(id));
        ioctl(fd, EVIOCGID, &id);
        unsigned long evb[(EV_MAX + 7) / 8];
        memset(evb, 0, sizeof(evb));
        ioctl(fd, EVIOCGBIT(0, sizeof(evb)), evb);
        int has_abs = 0, has_key = 0;
        if (evb[EV_ABS / 8] & (1 << (EV_ABS % 8))) has_abs = 1;
        if (evb[EV_KEY / 8] & (1 << (EV_KEY % 8))) has_key = 1;
        printf("%s r=%d name='%s' bus=%04x vid=%04x pid=%04x ver=%04x abs=%d key=%d\n",
               p, r, nm, id.bustype, id.vendor, id.product, id.version, has_abs, has_key);
        close(fd);
    }
    return 0;
}
