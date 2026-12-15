import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Reproject the expanded DEM and categorical mask to the original 10 km window. */
public class LocalDomain {
    static double x(double i){return 528+(.159353796*(i/1056-.5)+48.969630-49.045)*62827.053409876295*.048;}
    static double y(double i){return 528+(.089816798*(i/1056-.5)+55.775824-55.73)*111336.91176303565*.048;}
    public static void main(String[] args)throws Exception{
        Path root=Path.of("data/uslon-expanded");
        Path mask=root.resolve("water_mask_1056.u8");
        byte[] src=Files.readAllBytes(mask),dst=new byte[1056*1056];
        for(int j=0;j<1056;j++)for(int i=0;i<1056;i++)
            dst[j*1056+i]=src[(int)y(j+.5)*1056+(int)x(i+.5)];
        Files.write(mask,dst);
        double[] z=new double[1057*1057];
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(Path.of("atlas/dem1057-micrometres.gz")))))){
            for(int k=0;k<z.length;k++)z[k]=in.readInt()/1e6;
        }
        ByteBuffer buffer=ByteBuffer.allocate(z.length*4).order(ByteOrder.LITTLE_ENDIAN);
        try(BufferedWriter out=Files.newBufferedWriter(root.resolve("verkhny_uslon_expanded_dem_1057.csv"))){
            out.write("ix,iy,x_m,y_m,latitude,longitude,elevation_m\n");
            for(int j=0;j<=1056;j++)for(int i=0;i<=1056;i++){
                double u=x(i),v=y(j),a=u-(int)u,b=v-(int)v;
                int k=(int)v*1057+(int)u;
                double h=(1-b)*((1-a)*z[k]+a*z[k+1])+b*((1-a)*z[k+1057]+a*z[k+1058]);
                buffer.putFloat((float)h);
                out.write(i+","+j+","+(i*10000./1056-5000)+","+(j*10000./1056-5000)+","+
                    (55.775824+.089816798*(j/1056.-.5))+","+(48.969630+.159353796*(i/1056.-.5))+","+h+"\n");
            }
        }
        Files.write(root.resolve("elevation_nodes_1057.f32"),buffer.array());
    }
}
