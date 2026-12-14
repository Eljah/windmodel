import java.nio.file.*;
import java.util.*;
import java.io.*;

/** Area-weighted comparison of two piecewise-constant fields on the same 10 km domain. */
public class Compare {
    static double[][] field(Path path,int n)throws Exception {
        double[][] f=new double[n*n][];
        try(BufferedReader r=Files.newBufferedReader(path)){
            r.readLine();
            for(String line;(line=r.readLine())!=null;){
                String[] a=line.split(",");
                if(a[15].equals("1")) f[Integer.parseInt(a[0])+n*Integer.parseInt(a[1])]=new double[]{Double.parseDouble(a[9]),Double.parseDouble(a[10])};
            }
        }
        return f;
    }
    static int gcd(int a,int b){return b==0?a:gcd(b,a%b);}
    public static void main(String[] args)throws Exception{
        Locale.setDefault(Locale.ROOT);
        int n=Integer.parseInt(args[1]),m=Integer.parseInt(args[3]),l=n/gcd(n,m)*m;
        System.out.println("from_deg,shared_km2,mask_xor_km2,mean_old_mps,mean_new_mps,mae_speed_mps,rms_vector_difference_mps");
        for(int angle=0;angle<360;angle+=15){
            String name=String.format("d%03d/mast-water.csv",angle);
            double[][] a=field(Path.of(args[0],name),n),b=field(Path.of(args[2],name),m);
            double sx=0,sy=0,err=0,rms=0;
            int count=0,xor=0;
            for(int j=0;j<l;j++)for(int i=0;i<l;i++){
                double[] p=a[i*n/l+(j*n/l)*n],q=b[i*m/l+(j*m/l)*m];
                if(p==null||q==null){if(p!=q)xor++;continue;}
                double sp=Math.hypot(p[0],p[1]),sq=Math.hypot(q[0],q[1]);
                sx+=sp;sy+=sq;err+=Math.abs(sq-sp);
                rms+=Math.pow(q[0]-p[0],2)+Math.pow(q[1]-p[1],2);
                count++;
            }
            if(count==0)throw new IllegalArgumentException("Empty overlap");
            System.out.printf("%d,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f%n",angle,100.0*count/l/l,100.0*xor/l/l,sx/count,sy/count,err/count,Math.sqrt(rms/count));
        }
    }
}
