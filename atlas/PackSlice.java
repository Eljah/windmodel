import java.io.*;
import java.nio.file.*;
import java.util.zip.GZIPOutputStream;
import java.util.Locale;
/** Convert the original 15 m AGL slice to the same format used by the expanded solver. */
public class PackSlice {
    public static void main(String[] args)throws Exception{
        int n=Integer.parseInt(args[1]);
        for(int d=0;d<360;d+=15){
            String id=String.format(Locale.ROOT,"d%03d",d);
            Path dir=Path.of(args[0],id);
            float[] h=new float[n*n],uvw=new float[n*n*3];
            try(BufferedReader r=Files.newBufferedReader(dir.resolve("slice.csv"))){
                r.readLine();
                for(int k=0;k<n*n;k++){
                    String[] a=r.readLine().split(",");
                    if(Integer.parseInt(a[0])!=k%n||Integer.parseInt(a[1])!=k/n||Double.parseDouble(a[8])!=15)throw new IOException(id);
                    h[k]=Float.parseFloat(a[6]);
                    for(int i=0;i<3;i++)uvw[3*k+i]=Float.parseFloat(a[9+i]);
                }
                if(r.readLine()!=null)throw new IOException("Unexpected cells");
            }
            try(DataOutputStream out=new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(dir.resolve("levels.bin.gz"))))){
                out.writeInt(0x574e4431);out.writeInt(n);out.writeInt(n);out.writeInt(1);
                out.writeDouble(d);out.writeDouble(1800);out.writeInt(15);
                for(float v:h)out.writeFloat(v);
                for(float v:uvw)out.writeFloat(v);
            }
        }
    }
}
