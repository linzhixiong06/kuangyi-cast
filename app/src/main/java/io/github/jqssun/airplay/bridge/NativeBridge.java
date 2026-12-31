package io.github.jqssun.airplay.bridge;

import java.nio.ByteBuffer;
import java.util.Map;

/** JNI 接口，取自 jqssun/android-airplay-server（GPLv3），由 Kotlin 改写为 Java。 */
public final class NativeBridge {
    public static final int FT_MIRROR = 7, FT_AUDIO = 9;
    static { System.loadLibrary("airplay_native"); }

    public static native long nativeInit(RaopCallbackHandler cb, byte[] hwAddr, String name, String keyFile, boolean nohold, boolean requirePin);
    public static native int nativeStart(long h, int port);
    public static native void nativeStop(long h);
    public static native void nativeDestroy(long h);
    public static native void nativeSetDisplaySize(long h, int w, int height, int fps);
    public static native void nativeSetPlist(long h, String key, int value);
    public static native void nativeSetH265Enabled(long h, boolean on);
    public static native void nativeSetCodecs(long h, boolean alac, boolean aac);
    public static native void nativeSetHlsEnabled(long h, boolean on);
    public static native void nativeSetFeature(long h, int bit, boolean on);
    public static native Map<String, String> nativeGetRaopTxtRecords(long h);
    public static native Map<String, String> nativeGetAirplayTxtRecords(long h);
    public static native String nativeGetRaopServiceName(long h);
    public static native String nativeGetServerName(long h);
    public static native void nativeSetDefaultStreamValues(int sampleRate, int framesPerBurst);
    public static native boolean nativeServerAudioConfigure(long h, int cushionMs, int percentilePct, int oboeBufferFrames, boolean forceSwAlac,
            boolean forceSwAac, boolean realtimePriority, boolean lowLatency, boolean benchmarkLog);
    public static native boolean nativeServerAudioStart(long h);
    public static native void nativeServerAudioStop(long h);
    public static native void nativeServerAudioSetClientGain(long h, float gain);
    public static native void nativeServerAudioFormat(long h, int ct, int spf);
    public static native boolean nativeServerAudioDebug(long h, ByteBuffer buf);
}
