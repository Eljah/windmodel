package solver.verified;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/**
 * Native-cell Java2D renderer for a larger mast atlas. No wind interpolation,
 * rotation or synthetic field is used. Each source cell is a constant-colour
 * square; arrows take every second source cell (41.667 m at the requested grid).
 * The former renderer drew 18 arrows across 10 km, so this is about 13.3 times
 * denser per unit distance, while the computational grid is exactly 10 times finer.
 *
 * Usage: ExpandedAtlasRenderer RESULTS_ROOT [OUTPUT_DIR] [--preview=135]
 *        ExpandedAtlasRenderer --probe=PROBE_DIR [OUTPUT_DIR]
 *        ExpandedAtlasRenderer --coverage DATA_DIR OUTPUT_PNG
 *
 * Full atlases require all 24 completed independent cases at t=1800 s.
 * --preview accepts one completed case at its actual declared time and marks
 * shorter runs explicitly. Coverage mode reads terrain and water geography
 * only and explicitly states that no wind field has been calculated.
 */
public final class ExpandedAtlasRenderer {
    private static final Color BG = new Color(246,249,251), INK = new Color(24,48,66);
    private static final Color MUTED = new Color(82,104,119), TEAL = new Color(0,111,128);
    private static final Color AMBER = new Color(160,91,20), WATER = new Color(119,184,207);
    private static final Color[] PALETTE = {new Color(36,39,94),new Color(33,91,146),
        new Color(36,145,163),new Color(80,185,153),new Color(171,212,106),new Color(247,224,89)};
    private static final int ARROW_STRIDE = 2, PIXELS_PER_CELL = 4;
    private ExpandedAtlasRenderer() { }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless","true"); Locale.setDefault(Locale.ROOT);
        if (args.length == 3 && args[0].equals("--coverage")) {
            Grid data = coverage(Paths.get(args[1]));
            write(render(data,true,2),Paths.get(args[2]));
            return;
        }
        if(args.length>0&&args[0].startsWith("--probe=")){
            if(args.length>2)throw new IllegalArgumentException("Expected --probe=PROBE_DIR [OUTPUT_DIR]");
            Path dir=Paths.get(args[0].substring(8));
            if(args[0].length()==8)throw new IllegalArgumentException("Missing probe directory");
            renderProbe(dir,args.length==2?Paths.get(args[1]):dir.resolve("preview"));return;
        }
        if (args.length < 1) throw new IllegalArgumentException("Expected RESULTS_ROOT or --coverage DATA_DIR OUTPUT_PNG");
        Path root=Paths.get(args[0]), out=root.resolve("atlas-expanded"); Integer preview=null;
        for(int n=1;n<args.length;n++) {
            if(args[n].startsWith("--preview=")) preview=Integer.parseInt(args[n].substring(10));
            else if(args[n].startsWith("--")) throw new IllegalArgumentException("Unknown argument: "+args[n]);
            else out=Paths.get(args[n]);
        }
        if(preview!=null && (preview<0||preview>345||preview%15!=0)) throw new IllegalArgumentException("Direction must be 0..345 by 15");
        int first=preview==null?0:preview, end=preview==null?345:preview;
        Properties reference=null;
        // Do not publish a partially present 24-direction atlas.
        for(int d=first;d<=end;d+=15) {
            Properties p=caseMetadata(root.resolve(String.format("d%03d",d)),d,preview==null);
            if(reference!=null) comparable(reference,p); else reference=p;
        }
        Files.createDirectories(out);
        for(int d=first;d<=end;d+=15) {
            Grid grid=loadCase(root.resolve(String.format("d%03d",d)),d,preview==null);
            BufferedImage detailed=render(grid,false,detailedPixelsPerCell(grid.nx,grid.ny));
            write(detailed,out.resolve(String.format("wind-from-%03d.png",d)));
            BufferedImage small=new BufferedImage(1200,1260,BufferedImage.TYPE_INT_RGB);
            Graphics2D g=graphics(small);g.setColor(BG);g.fillRect(0,0,1200,1260);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            double factor=Math.min(1200.0/detailed.getWidth(),1260.0/detailed.getHeight());
            int w=(int)Math.round(detailed.getWidth()*factor),h=(int)Math.round(detailed.getHeight()*factor);
            g.drawImage(detailed,(1200-w)/2,(1260-h)/2,w,h,null);g.dispose();
            write(small,out.resolve(String.format("preview-from-%03d.png",d)));
            detailed.flush();small.flush();
        }
        if(preview==null) for(int group=0;group<6;group++) {
            BufferedImage sheet=new BufferedImage(2400,2560,BufferedImage.TYPE_INT_RGB);
            Graphics2D g=graphics(sheet);g.setColor(BG);g.fillRect(0,0,2400,2560);
            text(g,String.format("Верхний Услон · ветер от %03d°–%03d° · обзор четырёх детальных карт",group*60,group*60+45),35,32,27,INK,true);
            for(int n=0;n<4;n++) {
                BufferedImage panel=ImageIO.read(out.resolve(String.format("preview-from-%03d.png",group*60+n*15)).toFile());
                g.drawImage(panel,(n%2)*1200,40+(n/2)*1260,null);panel.flush();
            }
            g.dispose();write(sheet,out.resolve(String.format("directions-%03d-%03d.png",group*60,group*60+45)));sheet.flush();
        }
        Properties rendering=new Properties();
        rendering.setProperty("renderer","ExpandedAtlasRenderer");
        rendering.setProperty("colour_sampling","Every original calculation cell; constant colour inside cell; no velocity interpolation");
        rendering.setProperty("arrow_stride_cells",Integer.toString(ARROW_STRIDE));
        rendering.setProperty("arrow_spacing_x_m",Double.toString(ARROW_STRIDE*number(reference,"dx_m")));
        rendering.setProperty("arrow_spacing_y_m",Double.toString(ARROW_STRIDE*number(reference,"dy_m")));
        rendering.setProperty("arrow_length","constant; arrowheads indicate destination; colour indicates speed");
        rendering.setProperty("detailed_pixels_per_cell",Integer.toString(detailedPixelsPerCell(integer(reference,"nx"),integer(reference,"ny"))));
        rendering.setProperty("preview_sheets","Downscaled overviews only; native cells remain available in detailed maps and CSV");
        rendering.setProperty("full_24_direction_atlas",Boolean.toString(preview==null));
        rendering.setProperty("physical_time_s",reference.getProperty("time_s"));
        try(java.io.Writer writer=Files.newBufferedWriter(out.resolve("render-metadata.properties"),StandardCharsets.UTF_8)){
            rendering.store(writer,"Rendering provenance; no wind field synthesized by renderer");
        }
    }

    /** A diagnostic probe is never admitted to the full-atlas code path. */
    private static void renderProbe(Path dir,Path out)throws IOException{
        Properties p=probeMetadata(dir);
        int direction=integer(p,"wind_from_deg");
        Grid grid=loadCase(dir,direction,p);
        BufferedImage detailed=render(grid,false,detailedPixelsPerCell(grid.nx,grid.ny));
        String stem=String.format("probe-from-%03d",direction);
        write(detailed,out.resolve(stem+"-native.png"));
        int width=2112,height=(int)Math.round(width*(double)detailed.getHeight()/detailed.getWidth());
        BufferedImage chat=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=graphics(chat);g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(detailed,0,0,width,height,null);g.dispose();write(chat,out.resolve(stem+"-chat.png"));
        Properties rendering=new Properties();
        rendering.setProperty("renderer","ExpandedAtlasRenderer diagnostic probe preview");
        rendering.setProperty("execution_kind","diagnostic_probe");
        rendering.setProperty("source_directory",dir.toAbsolutePath().normalize().toString());
        rendering.setProperty("source_completion_marker","PROBE_COMPLETED");
        rendering.setProperty("source_csv","mast-water.csv");
        rendering.setProperty("full_24_direction_atlas","false");
        rendering.setProperty("actual_physical_time_s",p.getProperty("time_s"));
        rendering.setProperty("actual_steps",p.getProperty("steps"));
        rendering.setProperty("case_requested_end_time_s",p.getProperty("case_requested_end_time_s"));
        rendering.setProperty("full_case_time_reached",p.getProperty("full_case_time_reached"));
        rendering.setProperty("nx",p.getProperty("nx"));rendering.setProperty("ny",p.getProperty("ny"));
        rendering.setProperty("dx_m",p.getProperty("dx_m"));rendering.setProperty("dy_m",p.getProperty("dy_m"));
        rendering.setProperty("colour_sampling","Every original calculation cell; constant colour inside cell; no velocity interpolation");
        rendering.setProperty("arrow_stride_cells",Integer.toString(ARROW_STRIDE));
        rendering.setProperty("arrow_spacing_x_m",Double.toString(ARROW_STRIDE*grid.dx));
        rendering.setProperty("arrow_spacing_y_m",Double.toString(ARROW_STRIDE*grid.dy));
        rendering.setProperty("detailed_pixels_per_cell",Integer.toString(detailedPixelsPerCell(grid.nx,grid.ny)));
        rendering.setProperty("detailed_map_width_px",Integer.toString(grid.nx*detailedPixelsPerCell(grid.nx,grid.ny)));
        rendering.setProperty("chat_width_px",Integer.toString(width));
        rendering.setProperty("chat_sampling","Downscaled overview of the native map; not a new wind calculation");
        try(java.io.Writer writer=Files.newBufferedWriter(out.resolve("render-metadata.properties"),StandardCharsets.UTF_8)){
            rendering.store(writer,"INITIAL DIAGNOSTIC PROBE; actual time only, not the requested final atlas");
        }
        detailed.flush();chat.flush();
    }

    private static Grid coverage(Path data) throws IOException {
        String json=Files.readString(data.resolve("dem_provenance.json"));
        Matcher dims=Pattern.compile("\\\"cells\\\"\\s*:\\s*\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\]").matcher(json);
        if(!dims.find())throw new IOException("Missing cells in DEM provenance");
        Grid grid=new Grid(Integer.parseInt(dims.group(1)),Integer.parseInt(dims.group(2)));
        grid.dx=jsonNumber(json,"domain_width_m")/grid.nx;grid.dy=jsonNumber(json,"domain_height_m")/grid.ny;
        grid.centerLat=jsonNumber(json,"center_latitude_deg");grid.centerLon=jsonNumber(json,"center_longitude_deg");
        grid.mLat=jsonNumber(json,"meters_per_degree_latitude");grid.mLon=jsonNumber(json,"meters_per_degree_longitude");
        grid.h=readFloats(data.resolve("elevation_centres_"+grid.nx+".f32"),grid.n);
        grid.water=Files.readAllBytes(data.resolve("water_mask_"+grid.nx+".u8"));
        grid.cover=Files.readAllBytes(data.resolve("landcover_"+grid.nx+".u8"));
        if(grid.water.length!=grid.n||grid.cover.length!=grid.n)throw new IOException("Mask size differs from grid");
        for(int n=0;n<grid.n;n++)if(!Float.isFinite(grid.h[n])||(grid.water[n]!=0&&grid.water[n]!=1))throw new IOException("Invalid geography cell "+n);
        return grid;
    }

    private static Properties caseMetadata(Path dir,int direction,boolean full) throws IOException {
        for(String name:new String[]{"COMPLETED","metadata.properties","case.properties","summary.json","mast-water.csv"})
            if(!Files.isRegularFile(dir.resolve(name)))throw new IOException("Incomplete result, missing "+dir.resolve(name));
        Properties p=properties(dir.resolve("metadata.properties")),done=properties(dir.resolve("COMPLETED")),c=properties(dir.resolve("case.properties"));
        double time=number(p,"time_s");
        if(Math.abs(number(p,"wind_from_deg")-direction)>1e-6||Math.abs(number(done,"time_s")-time)>1e-6
            ||Math.abs(number(c,"end_time_s")-time)>1e-6)throw new IOException("Incomplete time/direction metadata in "+dir);
        if(full&&Math.abs(time-1800)>1e-6)throw new IOException("Full atlas requires completed 1800 s, got "+time+" in "+dir);
        if(Math.abs(number(p,"mast_height_m")-15)>1e-6)throw new IOException("This atlas requires the requested 15 m mast height");
        return p;
    }

    private static Properties probeMetadata(Path dir)throws IOException{
        for(String name:new String[]{"PROBE_COMPLETED","metadata.properties","case.properties","summary.json","mast-water.csv","probe-report.json"})
            if(!Files.isRegularFile(dir.resolve(name)))throw new IOException("Incomplete diagnostic probe, missing "+dir.resolve(name));
        if(Files.exists(dir.resolve("COMPLETED")))throw new IOException("Ambiguous diagnostic probe with ordinary COMPLETED marker: "+dir);
        Properties p=properties(dir.resolve("metadata.properties")),done=properties(dir.resolve("PROBE_COMPLETED")),c=properties(dir.resolve("case.properties"));
        String report=Files.readString(dir.resolve("probe-report.json")),summary=Files.readString(dir.resolve("summary.json"));
        if(!"diagnostic_probe".equals(p.getProperty("execution_kind"))||!"diagnostic_probe".equals(done.getProperty("execution_kind"))
                ||!"diagnostic_probe".equals(jsonString(report,"execution_kind"))||!"diagnostic_probe".equals(jsonString(summary,"execution_kind"))
                ||!"succeeded".equals(jsonString(report,"status")))throw new IOException("Probe has not successfully completed: "+dir);
        if(!"false".equals(done.getProperty("construct_only"))||!"true".equals(p.getProperty("initialization_complete"))
                ||jsonBoolean(report,"construct_only")||!jsonBoolean(report,"initialization_complete")||!jsonBoolean(report,"export_requested"))
            throw new IOException("Probe has no exported initialized wind field: "+dir);
        double time=number(p,"time_s"),requested=number(c,"end_time_s");
        if(time<0||time>requested+1e-7)throw new IOException("Invalid probe time");
        for(double q:new double[]{number(p,"actual_physical_time_s"),number(done,"actual_physical_time_s"),jsonNumber(report,"actual_physical_time_s"),
                jsonNumber(summary,"actual_physical_time_s"),jsonNumber(summary,"time_s")})
            if(Math.abs(q-time)>1e-7)throw new IOException("Disagreeing actual probe times: "+dir);
        for(double q:new double[]{number(p,"case_requested_end_time_s"),number(done,"case_requested_end_time_s"),jsonNumber(report,"case_requested_end_time_s"),jsonNumber(summary,"case_requested_end_time_s")})
            if(Math.abs(q-requested)>1e-7)throw new IOException("Disagreeing requested probe/case times: "+dir);
        boolean reached=time>=requested-1e-9;
        if(!Boolean.toString(reached).equals(p.getProperty("full_case_time_reached"))||!Boolean.toString(reached).equals(done.getProperty("full_case_time_reached"))
                ||jsonBoolean(report,"full_case_time_reached")!=reached||jsonBoolean(summary,"full_case_time_reached")!=reached)
            throw new IOException("Disagreeing completion claims in diagnostic probe: "+dir);
        int direction=integer(p,"wind_from_deg"),steps=integer(p,"steps");
        if(direction<0||direction>345||direction%15!=0||steps<0||steps>integer(done,"requested_probe_steps"))throw new IOException("Invalid probe direction/step count");
        if(Math.abs(number(c,"wind_from_deg")-direction)>1e-7||Math.abs(jsonNumber(report,"wind_from_deg")-direction)>1e-7
                ||integer(done,"actual_steps")!=steps||Math.abs(jsonNumber(report,"actual_steps")-steps)>1e-7||Math.abs(jsonNumber(summary,"steps")-steps)>1e-7)
            throw new IOException("Disagreeing diagnostic probe direction/steps: "+dir);
        for(String key:new String[]{"nx","ny","nz"})if(integer(p,key)!=integer(c,key))throw new IOException("Probe/case grid mismatch: "+key);
        double residual=jsonNumber(summary,"pressure_relative_residual");
        if(!(residual>=0&&residual<=number(c,"pressure_relative_tolerance")*1.05))throw new IOException("Probe pressure residual exceeds requested tolerance");
        if(Math.abs(number(p,"mast_height_m")-15)>1e-6)throw new IOException("This atlas requires the requested 15 m mast height");
        return p;
    }

    private static void comparable(Properties a,Properties b) throws IOException {
        for(String key:new String[]{"nx","ny","nz","dx_m","dy_m","dz_m","center_lat","center_lon","time_s","mast_height_m","wind_speed_mps","mast_plane_z_m","water_level_m","nu_m2ps","z_min_m","z_max_m"})
            if(Math.abs(number(a,key)-number(b,key))>1e-7)throw new IOException("Non-comparable atlas metadata: "+key);
        if(!a.getProperty("terrain_sha256","").equals(b.getProperty("terrain_sha256","")))throw new IOException("Different terrain sources in atlas");
    }

    private static Grid loadCase(Path dir,int direction,boolean full) throws IOException {
        return loadCase(dir,direction,caseMetadata(dir,direction,full));
    }

    private static Grid loadCase(Path dir,int direction,Properties p) throws IOException {
        Properties c=properties(dir.resolve("case.properties"));
        Grid grid=new Grid(integer(p,"nx"),integer(p,"ny"));grid.direction=direction;
        grid.dx=number(p,"dx_m");grid.dy=number(p,"dy_m");grid.centerLat=number(p,"center_lat");grid.centerLon=number(p,"center_lon");
        grid.time=number(p,"time_s");grid.inlet=number(p,"wind_speed_mps");grid.planeZ=number(p,"mast_plane_z_m");
        grid.probe="diagnostic_probe".equals(p.getProperty("execution_kind"));
        if(grid.probe){grid.steps=integer(p,"steps");grid.requestedTime=number(p,"case_requested_end_time_s");}
        byte[] seen=new byte[grid.n];int count=0,waterCount=0;double westLon=Double.NaN,eastLon=Double.NaN,southLat=Double.NaN,northLat=Double.NaN;
        try(BufferedReader r=Files.newBufferedReader(dir.resolve("mast-water.csv"),StandardCharsets.UTF_8)){
            String first=r.readLine();if(first==null)throw new IOException("Empty mast-water.csv");
            String[] names=first.replace("\uFEFF","").split(",",-1);Map<String,Integer> fields=new HashMap<>();
            for(int n=0;n<names.length;n++)fields.put(names[n].trim(),n);
            String line;int row=1;
            while((line=r.readLine())!=null){row++;if(line.trim().isEmpty())continue;String[] values=line.split(",",-1);
                if(values.length!=names.length)throw new IOException("CSV field count at "+dir+":"+row);
                int i=index(value(values,fields,"ix"),grid.nx),j=index(value(values,fields,"iy"),grid.ny),id=j*grid.nx+i;
                if(seen[id]!=0)throw new IOException("Duplicate cell "+id);seen[id]=1;count++;
                double x=value(values,fields,"x_m"),y=value(values,fields,"y_m"),lat=value(values,fields,"latitude"),lon=value(values,fields,"longitude");
                if(!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(lat)||!Double.isFinite(lon)||Math.abs(x-grid.x(i))>1e-5||Math.abs(y-grid.y(j))>1e-5)throw new IOException("Invalid cell coordinate "+id);
                if(i==0&&j==0){westLon=lon;southLat=lat;}if(i==grid.nx-1&&j==grid.ny-1){eastLon=lon;northLat=lat;}
                double h=value(values,fields,"terrain_m");if(!Double.isFinite(h))throw new IOException("Invalid terrain cell "+id);grid.h[id]=(float)h;
                double mask=value(values,fields,"water_mask");if(mask!=0&&mask!=1)throw new IOException("Invalid mask cell "+id);grid.water[id]=(byte)mask;
                if(mask==1){double u=value(values,fields,"u_mps"),v=value(values,fields,"v_mps"),z=value(values,fields,"z_m");
                    if(!Double.isFinite(u)||!Double.isFinite(v)||!Double.isFinite(z)||Math.abs(z-grid.planeZ)>1e-5)throw new IOException("Invalid water field / fixed plane at cell "+id);
                    grid.u[id]=(float)u;grid.v[id]=(float)v;waterCount++;
                }
            }
        }
        if(count!=grid.n||waterCount==0)throw new IOException("Incomplete or empty water field in "+dir);
        grid.mLon=(grid.nx-1)*grid.dx/(eastLon-westLon);grid.mLat=(grid.ny-1)*grid.dy/(northLat-southLat);
        if(!(grid.mLat>0&&grid.mLon>0)||!Double.isFinite(grid.mLat+grid.mLon))throw new IOException("Invalid geographical axes");
        String maskFile=c.getProperty("water_mask_file","");
        if(!maskFile.isEmpty()){
            int sx=integer(c,"water_mask_nx"),sy=integer(c,"water_mask_ny");
            byte[] source=Files.readAllBytes(Paths.get(maskFile));
            if(sx<1||sy<1||source.length!=(long)sx*sy)throw new IOException("Invalid geographical water mask size");
            grid.geoWater=new byte[grid.n];
            for(int j=0;j<grid.ny;j++)for(int i=0;i<grid.nx;i++){
                int sourceX=Math.min(sx-1,(int)((i+.5)*sx/grid.nx)),sourceY=Math.min(sy-1,(int)((j+.5)*sy/grid.ny));
                byte water=source[sourceY*sx+sourceX];if(water!=0&&water!=1)throw new IOException("Invalid geographical mask cell");
                grid.geoWater[j*grid.nx+i]=water;
            }
        }
        return grid;
    }

    private static BufferedImage render(Grid d,boolean coverage,int ppc) {
        int mapW=d.nx*ppc,mapH=d.ny*ppc;
        double scale=mapW/2112.0;int left=(int)Math.round(155*scale),top=(int)Math.round(230*scale);
        int width=mapW+(int)Math.round(280*scale),height=mapH+(int)Math.round((d.probe?570:525)*scale);
        BufferedImage im=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);Graphics2D g=graphics(im);
        g.setColor(BG);g.fillRect(0,0,width,height);
        text(g,coverage?"ВЕРХНИЙ УСЛОН — КАЗАНЬ — ЗЕЛЁНЫЙ БОР":"ВЕРХНИЙ УСЛОН / ВЕТЕР НА ВЫСОТЕ МАЧТЫ",left,(int)(51*scale),(int)(27*scale),TEAL,true);
        String title=coverage?"Расширенная область: 22 × 22 км":String.format("Ветер ОТ %03d° · 15 м над уровнем Волги",d.direction);
        text(g,title,left,(int)(112*scale),(int)(48*scale),INK,true);
        String subtitle=coverage?"Область подготовлена; поле ветра ещё не рассчитано":String.format("%.0f м/с на границе · %.0f с модельного времени · приближённый сценарий",d.inlet,d.time);
        if(d.probe){
            g.setColor(new Color(255,231,190));g.fillRoundRect(left-(int)(12*scale),(int)(132*scale),mapW+(int)(24*scale),(int)(49*scale),(int)(8*scale),(int)(8*scale));
            text(g,String.format("НАЧАЛЬНЫЙ КОНТРОЛЬНЫЙ ПРОГОН · t = %.6f с",d.time),left,(int)(166*scale),(int)(29*scale),new Color(147,50,15),true);
            text(g,String.format("%d × %d ячеек · шаг %.3f м · на границе %.0f м/с · шагов: %d · не итоговый атлас",d.nx,d.ny,d.dx,d.inlet,d.steps),left,(int)(207*scale),(int)(24*scale),AMBER,true);
        }else text(g,subtitle,left,(int)(166*scale),(int)(29*scale),coverage?AMBER:MUTED,coverage);
        if(!d.probe&&!coverage&&Math.abs(d.time-1800)>1e-6)text(g,String.format("КОНТРОЛЬНЫЙ ПРОГОН · %d × %d ячеек · шаг %.3f м · не итоговый атлас",d.nx,d.ny,d.dx),left,(int)(207*scale),(int)(24*scale),AMBER,true);
        else if(!d.probe)text(g,String.format("%d × %d ячеек · шаг %.3f × %.3f м · север сверху",d.nx,d.ny,d.dx,d.dy),left,(int)(207*scale),(int)(24*scale),MUTED,false);
        Rectangle2D.Double map=new Rectangle2D.Double(left,top,mapW,mapH);
        BufferedImage raster=new BufferedImage(d.nx,d.ny,BufferedImage.TYPE_INT_RGB);
        for(int j=0;j<d.ny;j++)for(int i=0;i<d.nx;i++){
            int id=j*d.nx+i;Color c;
            if(d.water[id]==1)c=coverage?WATER:palette(Math.hypot(d.u[id],d.v[id])/12.0);
            else if(d.geoWater!=null&&d.geoWater[id]==1)c=new Color(176,211,223);
            else {
                int a=j*d.nx+Math.max(0,i-1),b=j*d.nx+Math.min(d.nx-1,i+1),south=Math.max(0,j-1)*d.nx+i,north=Math.min(d.ny-1,j+1)*d.nx+i;
                double sx=(d.h[b]-d.h[a])/(2*d.dx),sy=(d.h[north]-d.h[south])/(2*d.dy);
                double light=(.5*sx-.5*sy+.8)/Math.sqrt(1+sx*sx+sy*sy);
                int shade=(int)Math.max(155,Math.min(242,224+30*(light-.8)-.08*(d.h[id]-45)));
                int code=d.cover[id]&255;
                c=code==10?new Color(Math.max(0,shade-15),Math.min(255,shade+2),Math.max(0,shade-15)):
                    code==50?new Color(shade,Math.max(0,shade-2),Math.min(255,shade+3)):new Color(shade,Math.min(255,shade+2),Math.min(255,shade+1));
            }
            raster.setRGB(i,d.ny-1-j,c.getRGB());
        }
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.drawImage(raster,left,top,mapW,mapH,null);raster.flush();
        Shape clip=g.getClip();g.clip(map);
        if(!coverage)drawArrows(g,d,map,ppc);
        drawGeoGrid(g,d,map,scale);
        if(coverage)oldWindow(g,d,map,scale);
        place(g,d,map,55.773,48.98,"Верхний Услон",-1,scale);
        place(g,d,map,55.790,49.124,"Казань",1,scale);
        place(g,d,map,55.777,49.124,"Нижний Кабан",1,scale);
        place(g,d,map,55.7503,49.146,"Средний Кабан",1,scale);
        place(g,d,map,55.724,49.154,"Верхний Кабан",1,scale);
        place(g,d,map,55.664670,49.033146,"Зелёный Бор · пристань",1,scale);
        g.setClip(clip);g.setColor(new Color(105,129,146));g.setStroke(new BasicStroke((float)(1.7*scale)));g.draw(map);
        int bottom=top+mapH;
        if(coverage){
            text(g,"Синее — вода по ESA WorldCover 2021. Рельеф — SRTM / Tilezen Skadi (EGM96).",left,bottom+(int)(78*scale),(int)(24*scale),MUTED,false);
            text(g,"Пунктир — прежняя область 10 × 10 км; новая область включает все три озера Кабан.",left,bottom+(int)(116*scale),(int)(24*scale),MUTED,false);
            text(g,"Новая расчётная сетка: 20,833 м; это в 10 раз мельче прежнего шага 208,333 м.",left,bottom+(int)(165*scale),(int)(28*scale),INK,true);
            text(g,"Исходный рельеф SRTM имеет шаг около 17 × 31 м: сетка не создаёт новых измерений.",left,bottom+(int)(209*scale),(int)(23*scale),MUTED,false);
        } else {
            int barW=(int)(590*scale),barH=(int)(20*scale),barY=bottom+(int)(68*scale);
            for(int x=0;x<barW;x++){g.setColor(palette((double)x/(barW-1)));g.drawLine(left+x,barY,left+x,barY+barH);}
            for(int n=0;n<=6;n++)text(g,n==6?"12+":Integer.toString(n*2),left+n*barW/6,barY+(int)(49*scale),(int)(22*scale),MUTED,false);
            text(g,"Горизонтальная скорость, м/с",left,barY-(int)(13*scale),(int)(25*scale),INK,true);
            text(g,String.format("Стрелки: направление, шаг %.1f × %.1f м; длина постоянная.",d.dx*ARROW_STRIDE,d.dy*ARROW_STRIDE),left,bottom+(int)(157*scale),(int)(25*scale),INK,false);
            text(g,"Точка: менее 0,2 м/с. Цвет каждой ячейки взят из расчёта без пространственной интерполяции.",left,bottom+(int)(198*scale),(int)(23*scale),MUTED,false);
            text(g,String.format("Плоскость z = %.0f м. Светло-синие Кабаны — ориентиры; мачтовое поле на них не показано.",d.planeZ),left,bottom+(int)(239*scale),(int)(22*scale),MUTED,false);
            if(d.probe)text(g,String.format("Показано начальное поле на t = %.6f с. Заданный расчёт до %.0f с ещё не выполнен.",d.time,d.requestedTime),left,bottom+(int)(286*scale),(int)(23*scale),new Color(147,50,15),true);
        }
        text(g,"© ESA WorldCover project 2021 · SRTM courtesy USGS · Mapzen / Tilezen",left,height-(int)(22*scale),(int)(20*scale),MUTED,false);
        g.dispose();return im;
    }

    private static void drawArrows(Graphics2D g,Grid d,Rectangle2D.Double m,int ppc){
        double length=ppc*2.0,head=ppc*.65;
        for(int j=1;j<d.ny;j+=ARROW_STRIDE)for(int i=1;i<d.nx;i+=ARROW_STRIDE){int id=j*d.nx+i;if(d.water[id]!=1)continue;
            double norm=Math.hypot(d.u[id],d.v[id]),x=m.x+(i+.5)*ppc,y=m.y+(d.ny-j-.5)*ppc;
            if(norm<.2){g.setColor(Color.WHITE);g.fill(new java.awt.geom.Ellipse2D.Double(x-1,y-1,2,2));continue;}
            double vx=d.u[id]/norm,vy=-d.v[id]/norm,x0=x-vx*length*.5,y0=y-vy*length*.5,x1=x+vx*length*.5,y1=y+vy*length*.5;
            Path2D a=new Path2D.Double();a.moveTo(x0,y0);a.lineTo(x1,y1);a.moveTo(x1-vx*head-vy*head*.6,y1-vy*head+vx*head*.6);a.lineTo(x1,y1);a.lineTo(x1-vx*head+vy*head*.6,y1-vy*head-vx*head*.6);
            g.setColor(new Color(12,38,52,210));g.setStroke(new BasicStroke(2.5f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));g.draw(a);
            g.setColor(new Color(255,255,255,240));g.setStroke(new BasicStroke(1.05f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));g.draw(a);
        }
    }

    private static void drawGeoGrid(Graphics2D g,Grid d,Rectangle2D.Double m,double s){
        Shape clip=g.getClip();g.setClip(null);g.setStroke(new BasicStroke((float)s));
        double west=d.centerLon-d.nx*d.dx/(2*d.mLon),east=d.centerLon+d.nx*d.dx/(2*d.mLon),south=d.centerLat-d.ny*d.dy/(2*d.mLat),north=d.centerLat+d.ny*d.dy/(2*d.mLat);
        for(double lon=Math.ceil(west/.05)*.05;lon<=east;lon+=.05){double x=px(d,m,lon);g.setColor(new Color(50,80,100,35));g.draw(new Line2D.Double(x,m.y,x,m.y+m.height));text(g,String.format("%.2f° E",lon),(int)(x-32*s),(int)(m.y+m.height+35*s),(int)(22*s),MUTED,false);}
        for(double lat=Math.ceil(south/.025)*.025;lat<=north;lat+=.025){double y=py(d,m,lat);g.setColor(new Color(50,80,100,35));g.draw(new Line2D.Double(m.x,y,m.x+m.width,y));text(g,String.format("%.3f° N",lat),(int)(m.x-137*s),(int)(y+7*s),(int)(22*s),MUTED,false);}
        g.setClip(clip);
    }

    private static void oldWindow(Graphics2D g,Grid d,Rectangle2D.Double m,double s){
        double lat0=55.775824,lon0=48.969630,phi=Math.toRadians(lat0),a=6378137,e2=6.6943799901413165e-3;
        double q=1-e2*Math.sin(phi)*Math.sin(phi),latScale=Math.PI/180*a*(1-e2)/Math.pow(q,1.5),lonScale=Math.PI/180*a/Math.sqrt(q)*Math.cos(phi);
        double x0=px(d,m,lon0-5000/lonScale),x1=px(d,m,lon0+5000/lonScale),y0=py(d,m,lat0+5000/latScale),y1=py(d,m,lat0-5000/latScale);
        g.setColor(new Color(163,86,23));g.setStroke(new BasicStroke((float)(3*s),BasicStroke.CAP_BUTT,BasicStroke.JOIN_MITER,10,new float[]{(float)(15*s),(float)(10*s)},0));
        g.draw(new Rectangle2D.Double(x0,y0,x1-x0,y1-y0));
        label(g,"Прежнее окно: 10 × 10 км",x0+22*s,y0+37*s,s,AMBER);
    }

    private static void place(Graphics2D g,Grid d,Rectangle2D.Double m,double lat,double lon,String name,int side,double s){
        double x=px(d,m,lon),y=py(d,m,lat);if(!m.contains(x,y))return;
        g.setColor(Color.WHITE);g.fill(new java.awt.geom.Ellipse2D.Double(x-6*s,y-6*s,12*s,12*s));g.setColor(INK);g.fill(new java.awt.geom.Ellipse2D.Double(x-3*s,y-3*s,6*s,6*s));
        Font f=new Font("DejaVu Sans",Font.BOLD,(int)(25*s));g.setFont(f);double textX=side>0?x+13*s:x-13*s-g.getFontMetrics().stringWidth(name);
        label(g,name,textX,y-11*s,s,INK);
    }
    private static void label(Graphics2D g,String name,double x,double y,double s,Color ink){
        g.setFont(new Font("DejaVu Sans",Font.BOLD,(int)(25*s)));int w=g.getFontMetrics().stringWidth(name);
        g.setColor(new Color(255,255,255,225));g.fillRoundRect((int)(x-7*s),(int)(y-27*s),(int)(w+14*s),(int)(35*s),(int)(5*s),(int)(5*s));
        g.setColor(ink);g.drawString(name,(float)x,(float)y);
    }
    private static double px(Grid d,Rectangle2D.Double m,double lon){return m.x+m.width*.5+(lon-d.centerLon)*d.mLon/(d.nx*d.dx)*m.width;}
    private static double py(Grid d,Rectangle2D.Double m,double lat){return m.y+m.height*.5-(lat-d.centerLat)*d.mLat/(d.ny*d.dy)*m.height;}
    private static Graphics2D graphics(BufferedImage im){Graphics2D g=im.createGraphics();g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);return g;}
    private static int detailedPixelsPerCell(int nx,int ny){return Math.max(PIXELS_PER_CELL,(int)Math.ceil(2112.0/Math.max(nx,ny)));}
    private static void text(Graphics2D g,String str,int x,int y,int size,Color color,boolean bold){g.setFont(new Font("DejaVu Sans",bold?Font.BOLD:Font.PLAIN,Math.max(10,size)));g.setColor(color);g.drawString(str,x,y);}
    private static Color palette(double x){double q=Math.max(0,Math.min(1,x))*(PALETTE.length-1);int n=Math.min(PALETTE.length-2,(int)q);double t=q-n;Color a=PALETTE[n],b=PALETTE[n+1];return new Color((int)Math.round(a.getRed()*(1-t)+b.getRed()*t),(int)Math.round(a.getGreen()*(1-t)+b.getGreen()*t),(int)Math.round(a.getBlue()*(1-t)+b.getBlue()*t));}
    private static void write(BufferedImage im,Path path)throws IOException{Path parent=path.toAbsolutePath().getParent();if(parent!=null)Files.createDirectories(parent);if(!ImageIO.write(im,"png",path.toFile()))throw new IOException("No PNG writer");System.out.println("Rendered "+path.toAbsolutePath()+" ("+im.getWidth()+"×"+im.getHeight()+")");}
    private static Properties properties(Path path)throws IOException{Properties p=new Properties();try(Reader r=Files.newBufferedReader(path,StandardCharsets.UTF_8)){p.load(r);}return p;}
    private static double number(Properties p,String key)throws IOException{try{double q=Double.parseDouble(p.getProperty(key));if(!Double.isFinite(q))throw new NumberFormatException();return q;}catch(RuntimeException e){throw new IOException("Invalid metadata "+key,e);}}
    private static int integer(Properties p,String key)throws IOException{double n=number(p,key);if(n!=(int)n)throw new IOException("Non-integer "+key);return (int)n;}
    private static double jsonNumber(String text,String key)throws IOException{Matcher m=Pattern.compile("\\\""+Pattern.quote(key)+"\\\"\\s*:\\s*([-+0-9.eE]+)").matcher(text);if(!m.find())throw new IOException("Missing "+key);double n=Double.parseDouble(m.group(1));if(!Double.isFinite(n))throw new IOException("Non-finite "+key);return n;}
    private static String jsonString(String text,String key)throws IOException{Matcher m=Pattern.compile("\\\""+Pattern.quote(key)+"\\\"\\s*:\\s*\\\"([^\\\"]*)\\\"").matcher(text);if(!m.find())throw new IOException("Missing string "+key);return m.group(1);}
    private static boolean jsonBoolean(String text,String key)throws IOException{Matcher m=Pattern.compile("\\\""+Pattern.quote(key)+"\\\"\\s*:\\s*(true|false)").matcher(text);if(!m.find())throw new IOException("Missing boolean "+key);return Boolean.parseBoolean(m.group(1));}
    private static float[] readFloats(Path path,int n)throws IOException{byte[] data=Files.readAllBytes(path);if(data.length!=4L*n)throw new IOException("Binary float size mismatch: "+path);float[] result=new float[n];ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(result);return result;}
    private static double value(String[] row,Map<String,Integer> map,String key)throws IOException{Integer col=map.get(key);if(col==null)throw new IOException("Missing CSV column "+key);try{return Double.parseDouble(row[col]);}catch(RuntimeException e){throw new IOException("Invalid CSV number "+key,e);}}
    private static int index(double q,int bound)throws IOException{int n=(int)q;if(q!=n||n<0||n>=bound)throw new IOException("Invalid grid index "+q);return n;}
    private static final class Grid{
        final int nx,ny,n;int direction,steps;boolean probe;double dx,dy,centerLat,centerLon,mLat,mLon,time,inlet,planeZ,requestedTime;float[] h,u,v;byte[] water,cover,geoWater;
        Grid(int nx,int ny){if(nx<2||ny<2||(long)nx*ny>20_000_000)throw new IllegalArgumentException("Invalid raster grid");this.nx=nx;this.ny=ny;this.n=nx*ny;h=new float[n];u=new float[n];v=new float[n];water=new byte[n];cover=new byte[n];}
        double x(int i){return(i+.5)*dx-nx*dx/2;}double y(int j){return(j+.5)*dy-ny*dy/2;}
    }
}
