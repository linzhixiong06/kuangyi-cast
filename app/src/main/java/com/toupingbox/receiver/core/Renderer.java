package com.toupingbox.receiver.core;

/** 播放端需要实现的接口。所有方法都可能在网络线程里被调用。 */
public interface Renderer {
    String STOPPED = "STOPPED", PLAYING = "PLAYING", PAUSED = "PAUSED_PLAYBACK",
            TRANSITIONING = "TRANSITIONING", NO_MEDIA = "NO_MEDIA_PRESENT";

    void setUri(String uri, String title, String mime, String metadata);
    void play();
    void pause();
    void stop();
    void seek(long ms);
    String state();
    String uri();
    String title();
    String metadata();
    String error();
    long position();
    long duration();
    int volume();
    void setVolume(int percent);
    boolean muted();
    void setMuted(boolean m);
}
