package cn.ihoop.lighttv;

import static cn.ihoop.lighttv.SourceRecovery.Action.NEXT_SOURCE;
import static cn.ihoop.lighttv.SourceRecovery.Action.OPEN_SERVER_INPUT;
import static cn.ihoop.lighttv.SourceRecovery.Action.RELOAD_PLAYLIST;
import static cn.ihoop.lighttv.SourceRecovery.Action.SHOW_DECODER_ERROR;
import static cn.ihoop.lighttv.SourceRecovery.Action.SHOW_STREAM_ERROR;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class SourceRecoveryTest {
    @Test
    public void triesAlternativesAndRefreshesOnceBeforeShowingServerInput() {
        SourceRecovery recovery = new SourceRecovery();
        recovery.playlistLoaded(true, null);
        recovery.tune(2);
        assertEquals(NEXT_SOURCE, recovery.failed("news", false));
        assertEquals(RELOAD_PLAYLIST, recovery.failed("news", false));
        recovery.playlistLoaded(false, "news");
        recovery.tune(2);
        assertEquals(NEXT_SOURCE, recovery.failed("news", false));
        assertEquals(OPEN_SERVER_INPUT, recovery.failed("news", false));
        assertEquals(SHOW_STREAM_ERROR, recovery.failed("news", false));
    }

    @Test
    public void successfulRetuneClearsTheAutomaticPrompt() {
        SourceRecovery recovery = new SourceRecovery();
        recovery.playlistLoaded(false, "news");
        recovery.tune(1);
        recovery.playing();
        assertEquals(SHOW_STREAM_ERROR, recovery.failed("news", false));
    }

    @Test
    public void changingTheChannelDoesNotTriggerThePreviousChannelsPrompt() {
        SourceRecovery recovery = new SourceRecovery();
        recovery.playlistLoaded(false, "news");
        recovery.tune(1);
        assertEquals(SHOW_STREAM_ERROR, recovery.failed("sports", false));
    }

    @Test
    public void decoderFailureDoesNotTreatTheCachedPlaylistAsStale() {
        SourceRecovery recovery = new SourceRecovery();
        recovery.playlistLoaded(true, null);
        recovery.tune(2);
        assertEquals(NEXT_SOURCE, recovery.failed("uhd", true));
        assertEquals(SHOW_DECODER_ERROR, recovery.failed("uhd", false));
        recovery.tune(1);
        assertEquals(RELOAD_PLAYLIST, recovery.failed("news", false));
    }

    @Test
    public void successfulAlternativeClearsThePreviousDecoderFailure() {
        SourceRecovery recovery = new SourceRecovery();
        recovery.playlistLoaded(true, null);
        recovery.tune(2);
        assertEquals(NEXT_SOURCE, recovery.failed("news", true));
        recovery.playing();
        assertEquals(RELOAD_PLAYLIST, recovery.failed("news", false));
    }
}
