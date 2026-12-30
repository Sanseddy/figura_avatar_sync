package dev.mirka.figura_avatar_sync;

import de.maxhenkel.voicechat.api.VoicechatClientApi;
import de.maxhenkel.voicechat.api.events.ClientReceiveSoundEvent;
import java.util.UUID;

/** Private copy for FiguraSVC. The audio thread owns the original buffer and event. */
public final class VoiceSample implements ClientReceiveSoundEvent {
    private final UUID speaker;
    private final VoicechatClientApi api;
    private short[] samples;

    public VoiceSample(UUID speaker, ClientReceiveSoundEvent source) {
        this.speaker = speaker;
        api = source.getVoicechat();
        samples = source.getRawAudio().clone();
    }

    @Override public UUID getId() { return speaker; }
    @Override public short[] getRawAudio() { return samples; }
    @Override public void setRawAudio(short[] audio) { samples = audio; }
    @Override public VoicechatClientApi getVoicechat() { return api; }
    @Override public boolean isCancellable() { return false; }
    @Override public boolean cancel() { return false; }
    @Override public boolean isCancelled() { return false; }
}
