package com.desmond.cloudcore;

import java.io.IOException;
import java.net.URI;
import javax.net.ssl.HttpsURLConnection;

/** A manual request to the project's public, static bundle channel. */
final class LibraryDownload {
    static final URI CHANNEL = URI.create("https://raw.githubusercontent.com/Lollilp/JARVIS-Android/"
            + "jarvis-cloud-core-lab/cloud-core-lab/commands/updates/latest.jarlib");

    static byte[] fetch() throws IOException {
        var request = (HttpsURLConnection) CHANNEL.toURL().openConnection();
        try {
            request.setInstanceFollowRedirects(false);
            request.setConnectTimeout(5000);
            request.setReadTimeout(5000);
            request.setUseCaches(false);
            request.setRequestProperty("Accept-Encoding", "identity");
            if (request.getResponseCode() != 200) throw new IOException("Library channel unavailable");
            int size = request.getContentLength();
            if (size > SignedLibraryUpdate.MAX_BUNDLE_BYTES) throw new IOException("Library bundle too large");
            try (var input = request.getInputStream()) {
                byte[] data = LanguageLibraryStore.readLimited(input, SignedLibraryUpdate.MAX_BUNDLE_BYTES);
                if (size >= 0 && size != data.length) throw new IOException("Incomplete library bundle");
                return data;
            }
        } finally {
            request.disconnect();
        }
    }
}
