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
    static void smooth(BufferedImage img,double[] speeds,int n,boolean mast){
        for(int j=0;j<SIZE;j++)for(int i=0;i<SIZE;i++){
            if(mast&&shore[j*SIZE+i]==0)continue;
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
                int alpha=(int)Math.round(255*(mast?shore[j*SIZE+i]:1)*fade(w/.45));
                if(alpha>0)img.setRGB(i,j,(alpha<<24)|color(sum/w));
            }
        }
    }
    static boolean wide;
    static final boolean local=Boolean.getBoolean("wind.local");
    static final int[] levels={15,30,50,100,200};
    static InputStream open(Path file)throws IOException{
        if(Files.isRegularFile(file))return new BufferedInputStream(Files.newInputStream(file));
        return new BufferedInputStream(new java.util.zip.GZIPInputStream(Files.newInputStream(Path.of(file+".gz"))));
    }
    static void above(Path dir,int n,int angle)throws Exception{
        try(DataInputStream in=new DataInputStream(open(dir.resolve("levels.bin")))){
            int count=wide?levels.length:1;
            check(in.readInt()==0x574e4431&&in.readInt()==n&&in.readInt()==n&&in.readInt()==count,"WND1 grid");
            check(in.readDouble()==angle&&in.readDouble()==1800,"azimuth/time");
            for(int i=0;i<count;i++)check(in.readInt()==levels[i],"height");
            float[] terrain=new float[n*n];
            for(int k=0;k<terrain.length;k++){
                terrain[k]=in.readFloat();
                check(Float.isFinite(terrain[k]),"ground");
            }
            for(int l=0;l<count;l++){
                BufferedImage img=new BufferedImage(SIZE,SIZE,BufferedImage.TYPE_INT_ARGB);
                double[] speeds=new double[n*n];
                String[] cells=wide?null:new String[n*n];
                // Per-cell centimetres/s, degrees clockwise, vertical cm/s and terrain metres.
                ByteBuffer packed=wide?ByteBuffer.allocate(n*n*8):null;
                for(int j=0;j<n;j++)for(int i=0;i<n;i++){
                    int k=(n-1-j)*n+i;
                    double u=in.readFloat(),v=in.readFloat(),w=in.readFloat(),s=Math.hypot(u,v);
                    check(Double.isFinite(s)&&Double.isFinite(w),"wind");
                    speeds[k]=s;
                    long to=Math.round((Math.toDegrees(Math.atan2(u,v))+360)%360)%360;
                    if(wide){
                        check(s<655.34&&Math.abs(w)<327.67,"packed velocity range");
                        packed.position(k*8);
                        packed.putShort((short)Math.round(s*100)).putShort((short)to)
                              .putShort((short)Math.round(w*100)).putShort((short)Math.round(terrain[j*n+i]));
                    }else cells[k]="["+Math.round(s*100)/100.0+","+to+","+Math.round(w*100)/100.0+","+Math.round(terrain[j*n+i])+"]";
                }
                smooth(img,speeds,n,false);
                String data=wide?"unpack('"+Base64.getEncoder().encodeToString(packed.array())+"')":"["+String.join(",",cells)+"]";
                save("h"+levels[l]+"d"+angle,img,data);
            }
            check(in.read()==-1,"trailing level data");
        }
    }
    /** Contours from the WorldCover water mask, in the same local metric coordinates. */
    static void coastline()throws IOException{
        byte[] mask=Files.readAllBytes(Path.of("data/uslon-expanded/water_mask_1056.u8"));
        check(mask.length==1056*1056,"water mask size");
        BufferedImage img=new BufferedImage(SIZE,SIZE,BufferedImage.TYPE_INT_ARGB);
        double[] f=new double[1056*1056];
        for(int j=1;j<1055;j++)for(int i=1;i<1055;i++){
            int k=(1055-j)*1056+i;
            double a=0;
            for(int y=-1;y<=1;y++)for(int x=-1;x<=1;x++)
                a+=mask[k+x+1056*y]*(x==0?2:1)*(y==0?2:1);
            f[i+j*1056]=a/16;
        }
        for(int j=2;j<SIZE-2;j++)for(int i=2;i<SIZE-2;i++){
            double x=(i+.5)*1056/SIZE-.5,y=(j+.5)*1056/SIZE-.5;
            int a=(int)x,b=(int)y,k=a+1056*b;
            double w=mix(mix(f[k],f[k+1],x-a),mix(f[k+1056],f[k+1057],x-a),y-b);
            int alpha=(int)Math.round(218*fade(1-Math.abs(w-.5)*2));
            if(alpha>0)img.setRGB(i,j,alpha<<24|0xd7fbff);
        }
        StringJoiner tiles=new StringJoiner(",","[","]");
        for(int y=0;y<2;y++)for(int x=0;x<2;x++){
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            ImageIO.write(img.getSubimage(x*512,y*512,512,512),"png",out);
            tiles.add("'data:image/png;base64,"+Base64.getEncoder().encodeToString(out.toByteArray())+"'");
        }
        Files.writeString(site.resolve("base.js"),"layers.coast={tiles:"+tiles+"};\n",StandardOpenOption.APPEND);
    }
    static void relief() throws Exception {
        FloatBuffer dem=ByteBuffer.wrap(Files.readAllBytes(Path.of("data/uslon-expanded/elevation_nodes_1057.f32")))
            .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        BufferedImage img=new BufferedImage(SIZE,SIZE,BufferedImage.TYPE_INT_RGB);
        for(int j=0;j<SIZE;j++) for(int i=0;i<SIZE;i++){
            double lat=55.775824+(.5-(j+.5)/SIZE)*.089816798;
            double lon=48.969630+((i+.5)/SIZE-.5)*.159353796;
            double u=528+(lon-49.045)*62827.05341*.048,v=528+(lat-55.730)*111336.91176*.048;
            if(wide){u=(i+.5)*1056/SIZE;v=(SIZE-j-.5)*1056/SIZE;}
            int x=(int)u,y=(int)v,k=x+y*1057;
            double z=mix(mix(dem.get(k),dem.get(k+1),u-x),
                         mix(dem.get(k+1057),dem.get(k+1058),u-x),v-y);
            shore[j*SIZE+i]=(float)fade((46.15-z)/1.3);
            int m=Math.max(1,Math.min(1055,x))+1057*Math.max(1,Math.min(1055,y));
            double light=(dem.get(m+1)-dem.get(m-1)-dem.get(m+1057)+dem.get(m-1057))*3.5;
            int tint=(int)Math.round(Math.max(-85,Math.min(34,light)));
            int h=(int)Math.min(42,Math.max(0,(z-45)*.28));
            img.setRGB(i,j,z<=45.5?0xafd2dc:new Color(175+h+tint,194+h/3+tint,156+h/3+tint).getRGB());
        }
        save("base",img,"[]");
        if(wide)coastline();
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
        try(BufferedReader in=new BufferedReader(new InputStreamReader(open(dir.resolve("mast-water.csv")),java.nio.charset.StandardCharsets.UTF_8))){
            in.readLine();
            for(String line;(line=in.readLine())!=null;){
                String[] a=line.split(",");
                int x=Integer.parseInt(a[0]),y=n-1-Integer.parseInt(a[1]),k=x+y*n;
                check(x>=0&&x<n&&y>=0&&y<n&&cells[k]==null&&Double.parseDouble(a[7])==60,"cell");
                cells[k]="null";
                if(a[15].equals("0"))continue;
                double u=Double.parseDouble(a[9]),v=Double.parseDouble(a[10]),s=Math.hypot(u,v);
                check(a[15].equals("1")&&Math.abs(s-Double.parseDouble(a[14]))<1e-6,"velocity");
                check(Math.abs(Double.parseDouble(a[4])-(wide&&!local?55.73:55.775824)-(.5-(y+.5)/n)*(wide&&!local?22000/111336.91176303565:.089816798))<1e-7 &&
                      Math.abs(Double.parseDouble(a[5])-(wide&&!local?49.045:48.96963)-((x+.5)/n-.5)*(wide&&!local?22000/62827.053409876295:.159353796))<1e-7,"extent");
                water++;
                bearing[k]=Math.atan2(-v,u);
                cells[k]=String.format(Locale.ROOT,"[%.2f,%d]",s,Math.round((Math.toDegrees(bearing[k])+450)%360)%360);
                speeds[k]=s;
            }
        }
        check(water>0&&!Arrays.asList(cells).contains(null),"incomplete");
        smooth(img,speeds,n,true);
        save("d"+angle,img,"["+String.join(",",cells)+"]");
        System.out.println(angle+" "+water);
    }
    public static void main(String[] args) throws Exception {
        int n=Integer.parseInt(args[1]);
        wide=args.length>2&&args[2].equals("expanded");
        Files.createDirectories(site);
        relief();
        for(int d=0;d<360;d+=15)layer(Path.of(args[0],String.format(Locale.ROOT,"d%03d",d)),n,d);
        boolean agl=wide||Files.exists(Path.of(args[0],"d000","levels.bin.gz"))||Files.exists(Path.of(args[0],"d000","levels.bin"));
        if(agl)for(int d=0;d<360;d+=15)above(Path.of(args[0],String.format(Locale.ROOT,"d%03d",d)),n,d);
        Files.writeString(site.resolve("index.html"),Files.readString(Path.of("atlas/index.html")).replace("@GRID@",Integer.toString(n)).replace("@KM@",wide?"22":"10").replace("@LEVELS@",wide?"15,30,50,100,200":agl?"15":""));
        Files.writeString(site.resolve(".nojekyll"),"\n");
    }
}
