#include <aaudio/AAudio.h>
#include <jni.h>
#include <stdint.h>

static void probe(aaudio_direction_t direction, jint *values) {
    AAudioStreamBuilder *builder = NULL;
    AAudioStream *stream = NULL;
    values[0] = AAudio_createStreamBuilder(&builder);
    if (values[0] != AAUDIO_OK) return;
    AAudioStreamBuilder_setDirection(builder, direction);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setChannelCount(builder, 1);
    values[0] = AAudioStreamBuilder_openStream(builder, &stream);
    AAudioStreamBuilder_delete(builder);
    if (values[0] != AAUDIO_OK) return;
    values[1] = AAudioStream_getSampleRate(stream);
    values[2] = AAudioStream_getFramesPerBurst(stream);
    values[3] = AAudioStream_getBufferSizeInFrames(stream);
    values[4] = AAudioStream_getPerformanceMode(stream);
    values[0] = AAudioStream_requestStart(stream);
    if (values[0] == AAUDIO_OK) {
        int16_t silence[256] = {0};
        int remaining = values[1] / 2;
        while (remaining > 0) {
            int frames = remaining < 256 ? remaining : 256;
            int result = direction == AAUDIO_DIRECTION_INPUT
                ? AAudioStream_read(stream, silence, frames, 100000000)
                : AAudioStream_write(stream, silence, frames, 100000000);
            if (result <= 0) {
                values[0] = result == 0 ? AAUDIO_ERROR_TIMEOUT : result;
                break;
            }
            remaining -= result;
            values[5] += result;
        }
        values[6] = AAudioStream_getXRunCount(stream);
        AAudioStream_requestStop(stream);
    }
    AAudioStream_close(stream);
}

JNIEXPORT jintArray JNICALL Java_studio_rico_MainActivity_probeAudio(JNIEnv *env, jclass type) {
    (void) type;
    jint values[14] = {0};
    probe(AAUDIO_DIRECTION_OUTPUT, values);
    probe(AAUDIO_DIRECTION_INPUT, values + 7);
    jintArray result = (*env)->NewIntArray(env, 14);
    if (result != NULL) (*env)->SetIntArrayRegion(env, result, 0, 14, values);
    return result;
}
