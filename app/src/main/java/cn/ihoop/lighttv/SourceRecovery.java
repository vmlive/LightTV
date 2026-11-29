package cn.ihoop.lighttv;

final class SourceRecovery {
    enum Action { NEXT_SOURCE, RELOAD_PLAYLIST, OPEN_SERVER_INPUT, SHOW_DECODER_ERROR, SHOW_STREAM_ERROR }

    private boolean cachedPlaylist;
    private String refreshedChannel;
    private int alternatives;
    private boolean decoderError;

    void playlistLoaded(boolean fromCache, String refreshedChannel) {
        cachedPlaylist = fromCache;
        this.refreshedChannel = refreshedChannel;
    }

    void tune(int sourceCount) {
        alternatives = sourceCount - 1;
        decoderError = false;
    }

    void playing() {
        refreshedChannel = null;
        decoderError = false;
    }

    Action failed(String channel, boolean decoder) {
        decoderError |= decoder;
        if (alternatives > 0) {
            alternatives--;
            return Action.NEXT_SOURCE;
        }
        if (decoderError) return Action.SHOW_DECODER_ERROR;
        if (cachedPlaylist) {
            cachedPlaylist = false;
            return Action.RELOAD_PLAYLIST;
        }
        if (channel.equals(refreshedChannel)) {
            refreshedChannel = null;
            return Action.OPEN_SERVER_INPUT;
        }
        return Action.SHOW_STREAM_ERROR;
    }
}
