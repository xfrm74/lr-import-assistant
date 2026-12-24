#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>

/* Reset USB portu nad otevřeným zařízením (totéž jako libusb_reset_device). Vrací 0, nebo errno. */
JNIEXPORT jint JNICALL
Java_cz_soukr_lria_UsbControl_reset(JNIEnv *env, jobject thiz, jint fd) {
    return ioctl(fd, USBDEVFS_RESET, 0) < 0 ? errno : 0;
}

/* Vrátí rozhraní ovladači jádra. Vrací 0, nebo errno (EBUSY = ovladač už ho má, to je v pořádku). */
JNIEXPORT jint JNICALL
Java_cz_soukr_lria_UsbControl_attachDriver(JNIEnv *env, jobject thiz, jint fd, jint iface) {
    struct usbdevfs_ioctl cmd = { .ifno = iface, .ioctl_code = USBDEVFS_CONNECT, .data = 0 };
    return ioctl(fd, USBDEVFS_IOCTL, &cmd) < 0 ? errno : 0;
}
