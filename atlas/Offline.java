import java.nio.file.*;
/** Bundle the already generated site into one local HTML file. */
public class Offline {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        StringBuilder all = new StringBuilder(Files.readString(dir.resolve("base.js")));
        for(int i=0;i<360;i+=15) all.append(Files.readString(dir.resolve("d"+i+".js")));
        String template = Files.readString(dir.resolve("index.html"));
        if(!template.contains("render('base','base');select(135)")) throw new IllegalStateException("Unknown page");
        Files.writeString(Path.of(args[1]), template.replace("render('base','base');select(135)",all+"\nrender('base','base');select(135)"));
    }
}
