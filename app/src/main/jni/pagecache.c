#include <fcntl.h>
#include <jni.h>

/* Vyhodí stránky souboru z mezipaměti (Android tohle volání v Java API nemá). */
JNIEXPORT void JNICALL
Java_cz_soukr_lria_PageCache_drop(JNIEnv *env, jobject thiz, jint fd) {
    posix_fadvise(fd, 0, 0, POSIX_FADV_DONTNEED);
}
