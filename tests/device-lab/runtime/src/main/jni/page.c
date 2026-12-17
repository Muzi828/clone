#include <jni.h>
#include <unistd.h>

JNIEXPORT jint JNICALL
Java_com_clonebox_runtimeprobe_RuntimeApp_pageSize(JNIEnv *env, jclass type) {
    return (jint)sysconf(_SC_PAGESIZE);
}
