#include <jni.h>
#include <stddef.h>
#include <stdint.h>

extern int32_t carthor_extract_legacy(const uint8_t *raw, size_t raw_size,
                                     const uint8_t *path, size_t path_size);
extern int32_t carthor_rebuild_early(const uint8_t *raw, size_t raw_size, const uint8_t *ids,
                                     const char *boot, const char *game, const char *edited,
                                     const char *destination);

JNIEXPORT jint JNICALL
Java_com_kouzex_thorsms4_LegacyCtrSave_extract(JNIEnv *env, jclass type,
                                             jbyteArray raw, jbyteArray path) {
    (void)type;
    jbyte *raw_bytes = (*env)->GetByteArrayElements(env, raw, NULL);
    if (raw_bytes == NULL) return -2;
    jbyte *path_bytes = (*env)->GetByteArrayElements(env, path, NULL);
    if (path_bytes == NULL) {
        (*env)->ReleaseByteArrayElements(env, raw, raw_bytes, JNI_ABORT);
        return -2;
    }
    jint result = carthor_extract_legacy((const uint8_t *)raw_bytes,
        (size_t)(*env)->GetArrayLength(env, raw), (const uint8_t *)path_bytes,
        (size_t)(*env)->GetArrayLength(env, path));
    (*env)->ReleaseByteArrayElements(env, path, path_bytes, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, raw, raw_bytes, JNI_ABORT);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_kouzex_thorsms4_LegacyCtrSave_rebuild(JNIEnv *env, jclass type, jbyteArray raw,
    jbyteArray ids, jstring boot, jstring game, jstring edited, jstring destination) {
    (void)type;
    if ((*env)->GetArrayLength(env, ids) != 8) return -1;
    jbyte id_bytes[8];
    (*env)->GetByteArrayRegion(env, ids, 0, 8, id_bytes);
    if ((*env)->ExceptionCheck(env)) return -2;
    const jstring inputs[] = {boot, game, edited, destination};
    const char *paths[4] = {NULL};
    jint result = -2;
    for (size_t i = 0; i < 4; ++i) {
        paths[i] = (*env)->GetStringUTFChars(env, inputs[i], NULL);
        if (paths[i] == NULL) goto release_paths;
    }
    jbyte *original = (*env)->GetByteArrayElements(env, raw, NULL);
    if (original != NULL) {
        result = carthor_rebuild_early((const uint8_t *)original,
            (size_t)(*env)->GetArrayLength(env, raw), (const uint8_t *)id_bytes,
            paths[0], paths[1], paths[2], paths[3]);
        (*env)->ReleaseByteArrayElements(env, raw, original, JNI_ABORT);
    }
release_paths:
    for (size_t i = 0; i < 4 && paths[i] != NULL; ++i)
        (*env)->ReleaseStringUTFChars(env, inputs[i], paths[i]);
    return result;
}
