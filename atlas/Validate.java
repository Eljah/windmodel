import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
/** Validate final 22 km outputs including all height planes before publication. */
public class Validate {
    static void require(boolean ok,String field)throws IOException{if(!ok)throw new IOException(field);}
    public static void main(String[] args)throws Exception{
        int n=Integer.parseInt(args[1]);
        String dem=null,mask=null;
        float[] reference=new float[n*n];
        for(int d=0;d<360;d+=15){
            Path dir=Path.of(args[0],String.format(Locale.ROOT,"d%03d",d));
            Properties p=new Properties();
            try(InputStream in=Files.newInputStream(dir.resolve("case.properties"))){p.load(in);}
            for(String item:("nx="+n+" ny="+n+" nz=72 length_x_m=22000 length_y_m=22000 z_min_m=5 z_max_m=725 wind_from_deg="+d+
                " wind_speed_mps=10 end_time_s=1800 mast_height_m=15 water_level_m=45 nu_m2ps=0.45 density_kgpm3=1.225 cfl=0.45").split(" ")){
                String[] pair=item.split("=");
                require(Double.parseDouble(p.getProperty(pair[0]))==Double.parseDouble(pair[1]),item);
            }
            p.clear();
            try(InputStream in=Files.newInputStream(dir.resolve("metadata.properties"))){p.load(in);}
            if(d==0){dem=p.getProperty("terrain_sha256");mask=p.getProperty("water_mask_sha256");}
            require(dem!=null&&mask!=null&&dem.equals(p.getProperty("terrain_sha256"))&&mask.equals(p.getProperty("water_mask_sha256")),"mixed terrain");
            try(DataInputStream in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(dir.resolve("levels.bin.gz")))))){
                require(in.readInt()==0x574e4431&&in.readInt()==n&&in.readInt()==n&&in.readInt()==5,"header");
                require(in.readDouble()==d&&in.readDouble()==1800,"direction or time");
                for(int h:new int[]{15,30,50,100,200})require(in.readInt()==h,"levels");
                for(int i=0;i<n*n;i++){
                    float h=in.readFloat();
                    if(d==0)reference[i]=h;
                    require(h==reference[i]&&Float.isFinite(h),"terrain");
                }
                for(int i=0;i<n*n*15;i++)require(Float.isFinite(in.readFloat()),"velocity");
                require(in.read()==-1,"trailing data");
            }
            System.out.println(dir+" OK");
        }
    }
}
