/*
 * The only part of this tool that cannot be Java: creating a kernel input device needs ioctls on
 * /dev/uinput, and Android's Java API has no door to them.
 *
 * Nothing here decides what a button means. The caller passes the key codes and the axis ranges
 * (see PadProfile); this file only turns them into a device and writes events into it.
 */
#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <string.h>
#include <unistd.h>
#include <sys/ioctl.h>
#include <linux/uinput.h>
#include <android/log.h>

#define TAG "SimPadNative"
#define LOG_E(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static int enable(int fd, int what, int code) {
    if (ioctl(fd, what, code) < 0) {
        LOG_E("ioctl 0x%x %d failed: %s", what, code, strerror(errno));
        return -1;
    }
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_jamlee_simpad_Uinput_create(JNIEnv *env, jclass cls, jstring name, jstring phys,
                                     jint bus, jint vendor, jint product, jint version,
                                     jintArray keys, jintArray axes,
                                     jintArray axisMin, jintArray axisMax) {
    (void) cls;
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) {
        /* This is the failure that matters: no root, or SELinux. Say which, because "打不开"
           on its own sends people looking for the wrong problem. */
        LOG_E("open /dev/uinput: %s", strerror(errno));
        return -errno;
    }
    if (enable(fd, UI_SET_EVBIT, EV_KEY) < 0) goto fail;
    if (enable(fd, UI_SET_EVBIT, EV_ABS) < 0) goto fail;
    if (enable(fd, UI_SET_EVBIT, EV_SYN) < 0) goto fail;

    jsize nk = (*env)->GetArrayLength(env, keys);
    jint *k = (*env)->GetIntArrayElements(env, keys, NULL);
    for (jsize i = 0; i < nk; i++) {
        if (k[i] >= 0 && enable(fd, UI_SET_KEYBIT, k[i]) < 0) {
            (*env)->ReleaseIntArrayElements(env, keys, k, JNI_ABORT);
            goto fail;
        }
    }
    (*env)->ReleaseIntArrayElements(env, keys, k, JNI_ABORT);

    struct uinput_user_dev dev;
    memset(&dev, 0, sizeof(dev));
    const char *nm = (*env)->GetStringUTFChars(env, name, NULL);
    strncpy(dev.name, nm, UINPUT_MAX_NAME_SIZE - 1);
    (*env)->ReleaseStringUTFChars(env, name, nm);
    dev.id.bustype = (unsigned short) bus;
    dev.id.vendor = (unsigned short) vendor;
    dev.id.product = (unsigned short) product;
    dev.id.version = (unsigned short) version;

    jsize na = (*env)->GetArrayLength(env, axes);
    jint *a = (*env)->GetIntArrayElements(env, axes, NULL);
    jint *lo = (*env)->GetIntArrayElements(env, axisMin, NULL);
    jint *hi = (*env)->GetIntArrayElements(env, axisMax, NULL);
    for (jsize i = 0; i < na; i++) {
        if (enable(fd, UI_SET_ABSBIT, a[i]) < 0) {
            (*env)->ReleaseIntArrayElements(env, axes, a, JNI_ABORT);
            (*env)->ReleaseIntArrayElements(env, axisMin, lo, JNI_ABORT);
            (*env)->ReleaseIntArrayElements(env, axisMax, hi, JNI_ABORT);
            goto fail;
        }
        dev.absmin[a[i]] = (__s32) lo[i];
        dev.absmax[a[i]] = (__s32) hi[i];
    }
    (*env)->ReleaseIntArrayElements(env, axes, a, JNI_ABORT);
    (*env)->ReleaseIntArrayElements(env, axisMin, lo, JNI_ABORT);
    (*env)->ReleaseIntArrayElements(env, axisMax, hi, JNI_ABORT);

    if (write(fd, &dev, sizeof(dev)) < 0) {
        LOG_E("write uinput_user_dev: %s", strerror(errno));
        goto fail;
    }
    /* phys becomes Android's "location" for this device, and location is part of the identifier
       the framework keys an InputDevice on. Two pads with the same name and ids and no phys are
       the *same* device as far as apps are concerned: they merge, and four slots look like two. */
    const char *ph = (*env)->GetStringUTFChars(env, phys, NULL);
    if (ioctl(fd, UI_SET_PHYS, ph) < 0) {
        LOG_E("UI_SET_PHYS %s: %s", ph, strerror(errno));
        (*env)->ReleaseStringUTFChars(env, phys, ph);
        goto fail;
    }
    (*env)->ReleaseStringUTFChars(env, phys, ph);
    if (ioctl(fd, UI_DEV_CREATE) < 0) {
        LOG_E("UI_DEV_CREATE: %s", strerror(errno));
        goto fail;
    }
    return fd;

fail:
    close(fd);
    return -errno;
}

JNIEXPORT void JNICALL
Java_com_jamlee_simpad_Uinput_emit(JNIEnv *env, jclass cls, jint fd, jint type, jint code, jint value) {
    (void) env; (void) cls;
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = (__u16) type;
    ev.code = (__u16) code;
    ev.value = (__s32) value;
    if (write(fd, &ev, sizeof(ev)) < 0) LOG_E("emit %d/%d: %s", type, code, strerror(errno));
}

JNIEXPORT void JNICALL
Java_com_jamlee_simpad_Uinput_sync(JNIEnv *env, jclass cls, jint fd) {
    (void) env; (void) cls;
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = EV_SYN;
    ev.code = SYN_REPORT;
    ev.value = 0;
    if (write(fd, &ev, sizeof(ev)) < 0) LOG_E("sync: %s", strerror(errno));
}

JNIEXPORT void JNICALL
Java_com_jamlee_simpad_Uinput_destroy(JNIEnv *env, jclass cls, jint fd) {
    (void) env; (void) cls;
    if (fd < 0) return;
    ioctl(fd, UI_DEV_DESTROY);
    close(fd);
}