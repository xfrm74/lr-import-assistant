#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>

/* Reset USB portu nad otevřeným zařízením (totéž jako libusb_reset_device). Vrací 0, nebo errno. */
JNIEXPORT jint JNICALL
Java_cz_soukr_lria_UsbPortReset_ioctlReset(JNIEnv *env, jobject thiz, jint fd) {
    return ioctl(fd, USBDEVFS_RESET, 0) < 0 ? errno : 0;
}
