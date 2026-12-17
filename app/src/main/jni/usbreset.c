#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>

/* Reset USB portu nad otevřeným zařízením (totéž jako libusb_reset_device). Vrací 0, nebo errno. */
JNIEXPORT jint JNICALL
Java_cz_soukr_lria_UsbPortReset_ioctlReset(JNIEnv *env, jobject thiz, jint fd) {
    return ioctl(fd, USBDEVFS_RESET, 0) < 0 ? errno : 0;
}

/* Vyhodí stránky souboru z mezipaměti (Android tohle volání v Java API nemá). */
JNIEXPORT void JNICALL
Java_cz_soukr_lria_PageCache_drop(JNIEnv *env, jobject thiz, jint fd) {
    posix_fadvise(fd, 0, 0, POSIX_FADV_DONTNEED);
}
