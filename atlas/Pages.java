import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

public class Pages {
    public static void main(String[] args)throws Exception{
        Path out=Files.createDirectories(Path.of(args[0]));
        String template=Files.readString(Path.of("atlas/index.html")).replace("@GRID@","528").replace("@KM@","22").replace("@LEVELS@","15,30,50,100,200");
        Map<String,String[]> labels=new TreeMap<>(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()));
        for(String line:Files.readAllLines(Path.of("atlas/labels.txt"))){
            String[] fields=line.split("[|]",-1);
            if(fields.length!=3||labels.put(fields[0],fields)!=null)throw new IllegalArgumentException(line);
        }
        Pattern keys=Pattern.compile(String.join("|",labels.keySet().stream().map(Pattern::quote).toList()));
        for(String lang:List.of("ru","tt","en")){
            int col=List.of("ru","tt","en").indexOf(lang);
            String html=keys.matcher(template).replaceAll(m->Matcher.quoteReplacement(labels.get(m.group())[col]))
                .replace("lang=\"ru\"","lang=\""+lang+"\"");
            if(col==2)html=html.replace(".replace('.',',')","");
            String suffix=lang.equals("tt")?"":"-"+lang;
            String guide="methods"+suffix+".html";
            Files.copy(Path.of("atlas",guide),out.resolve(guide),StandardCopyOption.REPLACE_EXISTING);
            html=html.replace("@GUIDE@",guide);
            for(String page:List.of("index","uslon")){
                Files.writeString(out.resolve(page+suffix+".html"),html);
                if(lang.equals("tt"))Files.writeString(out.resolve(page+"-tt.html"),html);
            }
        }
    }
}
