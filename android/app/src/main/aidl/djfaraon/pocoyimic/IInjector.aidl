package djfaraon.pocoyimic;

interface IInjector {
    String start(int targetUid) = 1;
    void stop() = 2;
    void writeMusic(in byte[] data) = 3;
    void clearMusic() = 4;
    void setGains(float voiceGain, float musicGain) = 5;
    boolean isLive() = 6;
    String status() = 7;
    void destroy() = 16777114;
}
