import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import javax.imageio.ImageIO;

/** Local square metric tiles, origin NW. Run from the repository root. */
public class Tiles {
    static final int SIZE=1024;
    static final Path site=Path.of("site");
    static final int[] palette={0x373368,0x345daa,0x208fb8,0x31c3b0,0xb2d86f,0xffcd55,0xf47746};
    static double value(String json,String key) {
        Matcher m=Pattern.compile("\""+key+"\"\\s*:\\s*([-+.0-9Ee]+)").matcher(json);
        if(!m.find()) throw new IllegalArgumentException(key);
        double v=Double.parseDouble(m.group(1));
        check(Double.isFinite(v),key);
        return v;
    }
    static void check(boolean ok,String detail) {
        if(!ok) throw new IllegalArgumentException(detail);
    }
    static void save(String name,BufferedImage img,String data) throws Exception {
        StringJoiner tiles=new StringJoiner(",","[","]");
        for(int y=0;y<2;y++) for(int x=0;x<2;x++){
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            ImageIO.write(img.getSubimage(x*512,y*512,512,512),"png",out);
            tiles.add("'data:image/png;base64,"+Base64.getEncoder().encodeToString(out.toByteArray())+"'");
        }
        Files.writeString(site.resolve(name+".js"),"layers['"+name+"']={tiles:"+tiles+",cells:"+data+"};\n");
    }
    static final float[] shore=new float[SIZE*SIZE];
    static double mix(double a,double b,double t){return a+(b-a)*t;}
    static double fade(double t){
        t=Math.max(0,Math.min(1,t));
        return t*t*(3-2*t);
    }
    static int color(double speed){
        double v=Math.min(6,speed/2);
        int i=Math.min(5,(int)v),rgb=0;
        for(int shift=0;shift<=16;shift+=8){
            int a=palette[i]>>shift&255,b=palette[i+1]>>shift&255;
            rgb|=(int)Math.round(mix(a,b,v-i))<<shift;
        }
        return rgb;
    }
    // Renormalize water weights, so missing land samples never act as zero speed.
    static void smooth(BufferedImage img,double[] speeds,int n){
        for(int j=0;j<SIZE;j++)for(int i=0;i<SIZE;i++){
            if(shore[j*SIZE+i]==0)continue;
            double x=(i+.5)*n/SIZE-.5,y=(j+.5)*n/SIZE-.5;
            int ix=(int)Math.floor(x),iy=(int)Math.floor(y);
            double sum=0,w=0;
            for(int dy=0;dy<2;dy++)for(int dx=0;dx<2;dx++){
                int a=Math.max(0,Math.min(n-1,ix+dx)),b=Math.max(0,Math.min(n-1,iy+dy));
                double speed=speeds[a+b*n];
                if(!Double.isFinite(speed))continue;
                double weight=(1-Math.abs(x-ix-dx))*(1-Math.abs(y-iy-dy));
                sum+=weight*speed;
                w+=weight;
            }
            if(w>0){
                int alpha=(int)Math.round(255*shore[j*SIZE+i]*fade(w/.45));
                if(alpha>0)img.setRGB(i,j,(alpha<<24)|color(sum/w));
            }
        }
    }
    static void relief() throws Exception {
        FloatBuffer dem=ByteBuffer.wrap(Files.readAllBytes(Path.of("data/uslon-expanded/elevation_nodes_1057.f32")))
            .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        BufferedImage img=new BufferedImage(SIZE,SIZE,BufferedImage.TYPE_INT_RGB);
        for(int j=0;j<SIZE;j++) for(int i=0;i<SIZE;i++){
            double lat=55.775824+(.5-(j+.5)/SIZE)*.089816798;
            double lon=48.969630+((i+.5)/SIZE-.5)*.159353796;
            double u=528+(lon-49.045)*62827.05341*.048,v=528+(lat-55.730)*111336.91176*.048;
            int x=(int)u,y=(int)v,k=x+y*1057;
            double z=mix(mix(dem.get(k),dem.get(k+1),u-x),
                         mix(dem.get(k+1057),dem.get(k+1058),u-x),v-y);
            shore[j*SIZE+i]=(float)fade((46.15-z)/1.3);
            double light=(dem.get(k+1)-dem.get(k-1)-dem.get(k+1057)+dem.get(k-1057))*3.5;
            int tint=(int)Math.round(Math.max(-85,Math.min(34,light)));
            int h=(int)Math.min(42,Math.max(0,(z-45)*.28));
            img.setRGB(i,j,z<=45.5?0xafd2dc:new Color(175+h+tint,194+h/3+tint,156+h/3+tint).getRGB());
        }
        save("base",img,"[]");
    }
    static void layer(Path dir,int n,int angle) throws Exception {
        String json=Files.readString(dir.resolve("summary.json"));
        check(value(json,"time_s")==1800 && value(json,"wind_from_deg")==angle &&
            value(json,"wind_speed_mps")==10 && value(json,"pressure_relative_residual")<=1e-7 &&
            Math.abs(value(json,"relative_net_flux"))<1e-6 && value(json,"divergence_rms_s1")<1e-7 &&
            json.replaceAll("\\s","").contains("\"grid\":["+n+","+n+",72]"),dir.toString());
        BufferedImage img=new BufferedImage(SIZE,SIZE,BufferedImage.TYPE_INT_ARGB);
        double[] speeds=new double[n*n];
        Arrays.fill(speeds,Double.NaN);
        String[] cells=new String[n*n];
        double[] bearing=new double[n*n];
        int water=0;
        try(BufferedReader in=Files.newBufferedReader(dir.resolve("mast-water.csv"))){
            in.readLine();
            for(String line;(line=in.readLine())!=null;){
                String[] a=line.split(",");
                int x=Integer.parseInt(a[0]),y=n-1-Integer.parseInt(a[1]),k=x+y*n;
                check(x>=0&&x<n&&y>=0&&y<n&&cells[k]==null&&Double.parseDouble(a[7])==60,"cell");
                cells[k]="null";
                if(a[15].equals("0"))continue;
                double u=Double.parseDouble(a[9]),v=Double.parseDouble(a[10]),s=Math.hypot(u,v);
                check(a[15].equals("1")&&Math.abs(s-Double.parseDouble(a[14]))<1e-6,"velocity");
                check(Math.abs(Double.parseDouble(a[4])-55.775824-(.5-(y+.5)/n)*.089816798)<1e-7 &&
                      Math.abs(Double.parseDouble(a[5])-48.96963-((x+.5)/n-.5)*.159353796)<1e-7,"extent");
                water++;
                bearing[k]=Math.atan2(-v,u);
                cells[k]=String.format(Locale.ROOT,"[%.2f,%d]",s,Math.round((Math.toDegrees(bearing[k])+450)%360)%360);
                speeds[k]=s;
            }
        }
        check(water>0&&!Arrays.asList(cells).contains(null),"incomplete");
        smooth(img,speeds,n);
        save("d"+angle,img,"["+String.join(",",cells)+"]");
        System.out.println(angle+" "+water);
    }
    public static void main(String[] args) throws Exception {
        int n=Integer.parseInt(args[1]);
        Files.createDirectories(site);
        relief();
        for(int d=0;d<360;d+=15)layer(Path.of(args[0],String.format(Locale.ROOT,"d%03d",d)),n,d);
        Files.writeString(site.resolve("index.html"),Files.readString(Path.of("atlas/index.html")).replace("@GRID@",Integer.toString(n)));
        Files.writeString(site.resolve(".nojekyll"),"\n");
    }
}
