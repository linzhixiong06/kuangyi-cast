/*
 * JNI for androidx.media3.decoder.ffmpeg (Java side from AndroidX Media3 1.2.1, Apache-2.0),
 * rewritten for current FFmpeg. Always outputs 16-bit stereo at no more than 48 kHz: projectors
 * and TVs have two speakers and many cheap ones refuse multichannel PCM.
 */
#include <android/log.h>
#include <jni.h>
#include <algorithm>
#include <cstring>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libavutil/opt.h>
#include <libswresample/swresample.h>
}

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "ffmpeg_audio", __VA_ARGS__)
#define LIB(RET, NAME, ...) extern "C" JNIEXPORT RET JNICALL Java_androidx_media3_decoder_ffmpeg_FfmpegLibrary_##NAME(JNIEnv *env, jclass, ##__VA_ARGS__)
#define DEC(RET, NAME, ...) extern "C" JNIEXPORT RET JNICALL Java_androidx_media3_decoder_ffmpeg_FfmpegAudioDecoder_##NAME(JNIEnv *env, jobject, ##__VA_ARGS__)

namespace {

constexpr int ERR_INVALID = -1, ERR_OTHER = -2, OUT_CHANNELS = 2, MAX_RATE = 48000;

struct Ctx {
    AVCodecContext *av = nullptr;
    SwrContext *swr = nullptr;
    AVPacket *pkt = nullptr;
    AVFrame *frame = nullptr;
    AVChannelLayout inLayout{};
    int inRate = 0, inFormat = -1, outRate = 0;

    ~Ctx() {
        swr_free(&swr);
        av_channel_layout_uninit(&inLayout);
        av_frame_free(&frame);
        av_packet_free(&pkt);
        avcodec_free_context(&av);
    }
};

int classify(int err) {
    char msg[AV_ERROR_MAX_STRING_SIZE] = {};
    av_strerror(err, msg, sizeof msg);
    LOGE("%s", msg);
    return err == AVERROR_INVALIDDATA ? ERR_INVALID : ERR_OTHER;
}

// (re)build the converter when the stream's format changes
bool prepare(Ctx *c) {
    const AVFrame *f = c->frame;
    if (c->swr && f->sample_rate == c->inRate && f->format == c->inFormat
            && av_channel_layout_compare(&f->ch_layout, &c->inLayout) == 0) return true;
    swr_free(&c->swr);
    av_channel_layout_uninit(&c->inLayout);
    if (f->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC) av_channel_layout_default(&c->inLayout, f->ch_layout.nb_channels);
    else if (av_channel_layout_copy(&c->inLayout, &f->ch_layout) < 0) return false;
    c->inRate = f->sample_rate;
    c->inFormat = f->format;
    if (!c->outRate) c->outRate = std::min(c->inRate, MAX_RATE);  // reported to Java once, so keep it fixed
    AVChannelLayout stereo = AV_CHANNEL_LAYOUT_STEREO;
    if (swr_alloc_set_opts2(&c->swr, &stereo, AV_SAMPLE_FMT_S16, c->outRate, &c->inLayout,
                            (AVSampleFormat)c->inFormat, c->inRate, 0, nullptr) < 0) return false;
    // full normalization makes 5.1 dialogue very quiet; allow some headroom, rare peaks clip softly
    if (c->inLayout.nb_channels > 2) av_opt_set_double(c->swr, "rematrix_maxval", 1.6, 0);
    return swr_init(c->swr) >= 0;
}

}  // namespace

LIB(jstring, ffmpegGetVersion) { return env->NewStringUTF(av_version_info()); }
LIB(jint, ffmpegGetInputBufferPaddingSize) { return AV_INPUT_BUFFER_PADDING_SIZE; }
LIB(jboolean, ffmpegHasDecoder, jstring name) {
    const char *n = env->GetStringUTFChars(name, nullptr);
    const bool ok = n && avcodec_find_decoder_by_name(n);
    if (n) env->ReleaseStringUTFChars(name, n);
    return ok;
}

DEC(jlong, ffmpegInitialize, jstring name, jbyteArray extra) {
    const char *n = env->GetStringUTFChars(name, nullptr);
    const AVCodec *codec = n ? avcodec_find_decoder_by_name(n) : nullptr;
    if (n) env->ReleaseStringUTFChars(name, n);
    if (!codec) return 0;
    Ctx *c = new Ctx();
    c->av = avcodec_alloc_context3(codec);
    c->pkt = av_packet_alloc();
    c->frame = av_frame_alloc();
    if (!c->av || !c->pkt || !c->frame) { delete c; return 0; }
    if (extra) {
        const int len = env->GetArrayLength(extra);
        c->av->extradata = (uint8_t *)av_mallocz(len + AV_INPUT_BUFFER_PADDING_SIZE);
        if (!c->av->extradata) { delete c; return 0; }
        c->av->extradata_size = len;
        env->GetByteArrayRegion(extra, 0, len, (jbyte *)c->av->extradata);
    }
    // decode every channel: the embedded TrueHD stereo substream may lack the centre (dialogue)
    c->av->err_recognition = AV_EF_IGNORE_ERR;
    const int r = avcodec_open2(c->av, codec, nullptr);
    if (r < 0) { classify(r); delete c; return 0; }
    return (jlong)c;
}

DEC(jint, ffmpegDecode, jlong h, jobject in, jint inSize, jobject out, jint outSize) {
    Ctx *c = (Ctx *)h;
    if (!c || !in || !out || inSize < 0) return ERR_OTHER;
    uint8_t *src = (uint8_t *)env->GetDirectBufferAddress(in), *dst = (uint8_t *)env->GetDirectBufferAddress(out);
    if (!src || !dst) return ERR_OTHER;
    c->pkt->data = src;
    c->pkt->size = inSize;
    int r = avcodec_send_packet(c->av, c->pkt);
    c->pkt->data = nullptr;
    c->pkt->size = 0;
    if (r < 0 && r != AVERROR(EAGAIN)) return classify(r);
    int written = 0;
    while ((r = avcodec_receive_frame(c->av, c->frame)) >= 0) {
        if (!prepare(c)) { av_frame_unref(c->frame); return ERR_OTHER; }
        uint8_t *p = dst + written;
        const int room = (outSize - written) / (OUT_CHANNELS * 2);
        const int n = swr_convert(c->swr, &p, room, (const uint8_t **)c->frame->extended_data, c->frame->nb_samples);
        av_frame_unref(c->frame);
        if (n < 0) return classify(n);
        written += n * OUT_CHANNELS * 2;
    }
    if (r != AVERROR(EAGAIN) && r != AVERROR_EOF) return classify(r);
    return written;
}

DEC(jint, ffmpegGetChannelCount, jlong) { return OUT_CHANNELS; }
DEC(jint, ffmpegGetSampleRate, jlong h) { return h ? ((Ctx *)h)->outRate : 0; }
DEC(jlong, ffmpegReset, jlong h, jbyteArray) {
    Ctx *c = (Ctx *)h;
    if (!c) return 0;
    avcodec_flush_buffers(c->av);
    swr_free(&c->swr);
    return h;
}
DEC(void, ffmpegRelease, jlong h) { delete (Ctx *)h; }
