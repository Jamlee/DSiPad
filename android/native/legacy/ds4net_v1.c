// ds4net.c —— 在 Android shell 用户下直接读 /dev/input，按 ~60Hz 通过 UDP 发手柄状态
// 不依赖 App 焦点，因此熄屏 / 后台都能持续工作
// 编译（NDK）：
//   aarch64-linux-android21-clang -O2 -static -o ds4net ds4net.c
// 运行（adb shell，需 shell 属于 input 组）：
//   nohup /data/local/tmp/ds4net 192.168.31.123 9000 > /data/local/tmp/ds4net.log 2>&1 &

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <sys/ioctl.h>
#include <sys/select.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <linux/input.h>
#include <time.h>

#define MAX_BITS 32

static int bits[MAX_BITS];
static int lx, ly, rx, ry, l2, r2, hx, hy;   /* 原始值，范围由设备 absinfo 决定 */

/* 各轴的实际范围（不同手柄/内核版本差异很大：DS4 在 Android 上是 0..255 中心 128） */
static struct input_absinfo ai_x, ai_y, ai_rx, ai_ry, ai_z, ai_rz;

static void load_abs(int fd, int code, struct input_absinfo *ai) {
    memset(ai, 0, sizeof(*ai));
    if (ioctl(fd, EVIOCGABS(code), ai) != 0 || ai->maximum <= ai->minimum) {
        ai->minimum = 0; ai->maximum = 255; ai->value = 128;
    }
}

/* 摇杆：中心归一化到 0，两端到 ±1 */
static float norm_stick(const struct input_absinfo *ai, int v) {
    int mid  = (ai->minimum + ai->maximum) / 2;
    int half = (ai->maximum - ai->minimum) / 2;
    if (half <= 0) return 0.0f;
    float f = (float)(v - mid) / (float)half;
    if (f > 1.0f)  f = 1.0f;
    if (f < -1.0f) f = -1.0f;
    return f;
}

/* 扳机：0..1 */
static float norm_trigger(const struct input_absinfo *ai, int v) {
    int span = ai->maximum - ai->minimum;
    if (span <= 0) return 0.0f;
    float f = (float)(v - ai->minimum) / (float)span;
    if (f < 0.0f) f = 0.0f;
    if (f > 1.0f) f = 1.0f;
    return f;
}

static void set_bit(int idx, int on) { if (idx >= 0 && idx < MAX_BITS) bits[idx] = on; }

static int key_to_bit(unsigned short code) {
    switch (code) {
        case BTN_SOUTH:  return 0;   /* ✕ */
        case BTN_EAST:   return 1;   /* ○ */
        case BTN_NORTH:  return 2;   /* △ */
        case BTN_WEST:   return 3;   /* □ */
        case BTN_TL:     return 4;
        case BTN_TR:     return 5;
        case BTN_TL2:    return 6;
        case BTN_TR2:    return 7;
        case BTN_THUMBL: return 8;
        case BTN_THUMBR: return 9;
        case BTN_START:  return 10;
        case BTN_SELECT: return 11;
        case BTN_MODE:   return 12;
        default:         return -1;
    }
}

static unsigned int pack_bits(void) {
    unsigned int v = 0;
    for (int i = 0; i < MAX_BITS; i++) if (bits[i]) v |= (1u << i);
    if (hy < 0) v |= (1u << 29);
    if (hy > 0) v |= (1u << 30);
    if (hx < 0) v |= (1u << 31);
    return v;
}

/* 按设备名找 event 节点，找不到就用默认 */
static int find_device(char *out, size_t outlen) {
    char path[64], name[256];
    for (int i = 0; i < 32; i++) {
        snprintf(path, sizeof(path), "/dev/input/event%d", i);
        int fd = open(path, O_RDONLY | O_NONBLOCK);
        if (fd < 0) continue;
        memset(name, 0, sizeof(name));
        if (ioctl(fd, EVIOCGNAME(sizeof(name) - 1), name) >= 0) {
            if (strstr(name, "Wireless Controller") && !strstr(name, "Motion") &&
                !strstr(name, "Touchpad")) {
                close(fd);
                snprintf(out, outlen, "%s", path);
                return 1;
            }
        }
        close(fd);
    }
    return 0;
}

int main(int argc, char **argv) {
    const char *ip = argc > 1 ? argv[1] : "192.168.31.123";
    int port = argc > 2 ? atoi(argv[2]) : 9000;

    char dev[64] = "/dev/input/event10";
    if (!find_device(dev, sizeof(dev)) && access(dev, R_OK) != 0) {
        fprintf(stderr, "找不到手柄设备，也没有 %s\n", dev);
        return 2;
    }
    fprintf(stderr, "设备: %s\n", dev);

    int fd = open(dev, O_RDONLY | O_NONBLOCK);
    if (fd < 0) { fprintf(stderr, "打开失败: %s\n", strerror(errno)); return 3; }

    /* 读出每个轴的真实范围，避免把手柄量程写死 */
    load_abs(fd, ABS_X,  &ai_x);
    load_abs(fd, ABS_Y,  &ai_y);
    load_abs(fd, ABS_RX, &ai_rx);
    load_abs(fd, ABS_RY, &ai_ry);
    load_abs(fd, ABS_Z,  &ai_z);
    load_abs(fd, ABS_RZ, &ai_rz);
    lx = ai_x.value; ly = ai_y.value;
    rx = ai_rx.value; ry = ai_ry.value;
    l2 = ai_z.value;  r2 = ai_rz.value;
    fprintf(stderr, "轴范围: X %d..%d Y %d..%d RX %d..%d RY %d..%d Z %d..%d RZ %d..%d\n",
            ai_x.minimum, ai_x.maximum, ai_y.minimum, ai_y.maximum,
            ai_rx.minimum, ai_rx.maximum, ai_ry.minimum, ai_ry.maximum,
            ai_z.minimum, ai_z.maximum, ai_rz.minimum, ai_rz.maximum);

    int sock = socket(AF_INET, SOCK_DGRAM, 0);
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_port = htons(port);
    if (inet_pton(AF_INET, ip, &addr.sin_addr) != 1) {
        fprintf(stderr, "IP 不合法: %s\n", ip); return 4;
    }
    fprintf(stderr, "目标: %s:%d\n", ip, port);

    struct input_event ev;
    long seq = 0;
    time_t last_stat = time(NULL);

    while (1) {
        fd_set rfds;
        FD_ZERO(&rfds); FD_SET(fd, &rfds);
        struct timeval tv = { 0, 16000 };   /* 16ms */
        int r = select(fd + 1, &rfds, NULL, NULL, &tv);

        if (r > 0) {
            /* 把可读的事件全部读空 */
            while (read(fd, &ev, sizeof(ev)) == (ssize_t)sizeof(ev)) {
                if (ev.type == EV_KEY) {
                    int b = key_to_bit(ev.code);
                    if (b >= 0) set_bit(b, ev.value);
                } else if (ev.type == EV_ABS) {
                    switch (ev.code) {
                        case ABS_X:    lx = ev.value; break;
                        case ABS_Y:    ly = ev.value; break;
                        case ABS_RX:   rx = ev.value; break;
                        case ABS_RY:   ry = ev.value; break;
                        case ABS_Z:    l2 = ev.value; break;
                        case ABS_RZ:   r2 = ev.value; break;
                        case ABS_HAT0X:hx = ev.value; break;
                        case ABS_HAT0Y:hy = ev.value; break;
                        default: break;
                    }
                }
            }
        }

        /* 发送一帧 */
        char buf[160];
        snprintf(buf, sizeof(buf), "DS4 %ld %x %.3f %.3f %.3f %.3f %.3f %.3f %d %d",
                 seq++, pack_bits(),
                 norm_stick(&ai_x, lx), norm_stick(&ai_y, ly),
                 norm_stick(&ai_rx, rx), norm_stick(&ai_ry, ry),
                 norm_trigger(&ai_z, l2), norm_trigger(&ai_rz, r2),
                 hx, hy);
        sendto(sock, buf, strlen(buf), 0, (struct sockaddr *)&addr, sizeof(addr));

        time_t now = time(NULL);
        if (now - last_stat >= 60) {
            last_stat = now;
            fprintf(stderr, "运行中 seq=%ld bits=0x%x L=%d/%d R=%d/%d\n",
                    seq, pack_bits(), lx, ly, rx, ry);
        }
    }
    return 0;
}
