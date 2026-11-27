package serverhaven.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reads and writes the server's eula.txt. */
public final class Eula {
    public static final String URL = "https://aka.ms/MinecraftEULA";

    private Eula() {}

    public static boolean isAccepted(Path serverDir) {
        Path file = serverDir.resolve("eula.txt");
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try {
            return "true".equalsIgnoreCase(PropertiesFile.load(file).get("eula"));
        } catch (IOException e) {
            return false;
        }
    }

    /** Sets eula=true, keeping the header comment the server wrote. */
    public static void accept(Path serverDir) throws IOException {
        Path file = serverDir.resolve("eula.txt");
        if (Files.isRegularFile(file)) {
            PropertiesFile props = PropertiesFile.load(file);
            props.set("eula", "true");
            props.save(file);
        } else {
            Files.writeString(file, "#By changing the setting below to TRUE you are indicating your agreement to our EULA ("
                    + URL + ").\neula=true\n");
        }
    }
}
