package djfaraon.pocoyimic;

interface IInjector {
    String start(int targetUid);
    void stop();
    void writeMusic(in byte[] data);
    void clearMusic();
    void setGains(float voiceGain, float musicGain);
    boolean isLive();
    String status();
    void destroy() = 16777114;
}
