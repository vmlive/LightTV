package cn.ihoop.lighttv;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

final class PlaylistSnapshot {
    private PlaylistSnapshot() {}

    static void write(DataOutputStream output, Playlist playlist) throws IOException {
        output.writeInt(playlist.channels.size());
        for (Playlist.Channel channel : playlist.channels) {
            output.writeUTF(channel.group);
            output.writeUTF(channel.name);
            writeOptional(output, channel.tvgId);
            writeOptional(output, channel.tvgName);
            writeOptional(output, channel.logo == null ? null : channel.logo.toASCIIString());
            writeUrls(output, channel.sources);
        }
        writeUrls(output, playlist.guideUrls);
    }

    static Playlist read(DataInputStream input) throws IOException {
        int count = readCount(input, 100_000);
        List<Playlist.Channel> channels = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String group = input.readUTF();
            String name = input.readUTF();
            String id = readOptional(input);
            String tvgName = readOptional(input);
            String logo = readOptional(input);
            List<URI> sources = readUrls(input, 1000);
            if (name.isEmpty() || sources.isEmpty()) throw new IOException("Invalid cached channel");
            channels.add(new Playlist.Channel(group, name, id, tvgName,
                    logo == null ? null : URI.create(logo), sources));
        }
        return new Playlist(channels, readUrls(input, 20));
    }

    private static void writeOptional(DataOutputStream output, String value) throws IOException {
        output.writeBoolean(value != null);
        if (value != null) output.writeUTF(value);
    }

    private static String readOptional(DataInputStream input) throws IOException {
        return input.readBoolean() ? input.readUTF() : null;
    }

    private static void writeUrls(DataOutputStream output, List<URI> urls) throws IOException {
        output.writeInt(urls.size());
        for (URI url : urls) output.writeUTF(url.toASCIIString());
    }

    private static List<URI> readUrls(DataInputStream input, int max) throws IOException {
        int count = readCount(input, max);
        List<URI> urls = new ArrayList<>(count);
        for (int i = 0; i < count; i++) urls.add(URI.create(input.readUTF()));
        return urls;
    }

    static int readCount(DataInputStream input, int max) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > max) throw new IOException("Invalid cached item count");
        return count;
    }
}
