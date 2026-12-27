package dev.fastdfu;

import java.io.BufferedReader;
import java.io.IOException;

/** Only an audited Resource receives this interface. No game class is resolved at plugin startup. */
public interface JsonSource {
    BufferedReader fastdfu$openJson() throws IOException;

    static void opened() {
        Stats.JSON_READER.hit();
    }
}
