import java.io.*;
import java.nio.file.*;
import java.util.Locale;
import java.util.zip.*;
/** Exact compact storage for the regular 1057-node SRTM CSV. */
public class DemCache {
    public static void main(String[] args)throws IOException{
        Path cache=Path.of("atlas/dem1057-micrometres.gz");
        Path csv=Path.of(args[1]);
        if(args[0].equals("pack")){
            try(BufferedReader input=Files.newBufferedReader(csv);
                DataOutputStream output=new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(cache)))){
                input.readLine();
                for(int i=0;i<1057*1057;i++){
                    String line=input.readLine();
                    output.writeInt(Math.toIntExact(Math.round(1e6*Double.parseDouble(line.substring(line.lastIndexOf(',')+1)))));
                }
                if(input.readLine()!=null)throw new IOException("Unexpected DEM length");
            }
            return;
        }
        if(!args[0].equals("unpack"))throw new IllegalArgumentException("pack or unpack");
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(cache))));
            BufferedWriter out=Files.newBufferedWriter(csv)){
            out.write("ix,iy,x_m,y_m,latitude,longitude,elevation_m\n");
            String[] p=new String[1057],lat=new String[1057],lon=new String[1057];
            for(int i=0;i<=1056;i++){
                double m=-11000+i*(22000.0/1056);
                p[i]=String.format(Locale.ROOT,"%.9f",m);
                lat[i]=String.format(Locale.ROOT,"%.12f",55.73+m/111336.91176303565);
                lon[i]=String.format(Locale.ROOT,"%.12f",49.045+m/62827.053409876295);
            }
            for(int y=0;y<=1056;y++)for(int x=0;x<=1056;x++){
                int z=in.readInt();
                if(z<0)throw new IOException("Unexpected height below EGM96 in this region");
                out.write(x+","+y+","+p[x]+","+p[y]+","+lat[y]+","+lon[x]+","+z/1000000+"."+Integer.toString(1000000+z%1000000).substring(1)+"\n");
            }
            if(in.read()!=-1)throw new IOException("Trailing data");
        }
    }
}
