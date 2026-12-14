import java.nio.file.*;
import java.util.regex.*;
/** Bundle exactly the layers referenced by the selected site. */
public class Offline {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        StringBuilder all = new StringBuilder(Files.readString(dir.resolve("base.js")));
        String template = Files.readString(dir.resolve("index.html"));
        Matcher m=Pattern.compile("heights=\\[([0-9,]*)\\]").matcher(template);
        if(!m.find())throw new IllegalArgumentException("Missing level list");
        for(int i=0;i<360;i+=15){
            all.append(Files.readString(dir.resolve("d"+i+".js")));
            for(String h:m.group(1).split(","))if(!h.isEmpty())
                all.append(Files.readString(dir.resolve("h"+h+"d"+i+".js")));
        }
        String token="render('base','base');select(135)";
        if(!template.contains(token))throw new IllegalStateException("Unknown page");
        Files.writeString(Path.of(args[1]),template.replace(token,all+"\n"+token));
    }
}
