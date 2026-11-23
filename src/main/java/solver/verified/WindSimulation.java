package solver.verified;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;
import java.util.stream.Stream;

/** Offline reproducible CLI: java -jar target/windmodel-2.0.0.jar cases/uslon-legacy45.properties */
public final class WindSimulation {
    private WindSimulation(){}
    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        Path configPath=Paths.get(args.length>0?args[0]:"cases/uslon-legacy45.properties");
        SimulationConfig c=SimulationConfig.load(configPath);
        if(args.length>1)throw new IllegalArgumentException("Expected one .properties case file");
        Path out=Paths.get(c.output);Files.createDirectories(out);
        if(Files.exists(out.resolve("summary.json")))throw new IOException("Completed output exists; choose a new output directory: "+out);
        Files.copy(configPath,out.resolve("case.properties"),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Terrain terrain=Terrain.load(Paths.get(c.terrainFile));MacSolver s=new MacSolver(c,terrain);
        long started=System.nanoTime();
        System.out.printf("Case %s | %dx%dx%d | from %.1f deg, speed %.2f m/s | dxyz %.3f %.3f %.3f m%n",c.caseName,s.nx,s.ny,s.nz,c.windFromDegrees,c.speed,s.dx,s.dy,s.dz);
        s.initialize();
        try(PrintWriter log=writer(out.resolve("diagnostics.csv"))){
            log.println("step,time_s,dt_s,cfl,max_speed_mps,div_rms_s1,div_max_s1,poisson_rel_residual,poisson_iterations,relative_change,kinetic_energy_j,mass_imbalance_fraction");
            writeDiagnostics(s,log);
            while(s.time<c.endTime-1e-9){
                if(s.step>=c.maxSteps)throw new ArithmeticException("Maximum steps reached before physical end time");
                double dt=Math.min(s.stableDt(),c.endTime-s.time);s.advance(dt);writeDiagnostics(s,log);
                if(s.step%c.outputEvery==0||s.time>=c.endTime-1e-9){
                    double[] d=s.diagnostics();System.out.printf("step=%d t=%.2f s dt=%.3f CFL=%.3f |V|max=%.3f divRMS=%.3e residual=%.2e CG=%d change=%.3e elapsed=%.1f s%n",s.step,s.time,dt,s.lastCfl,d[2],d[0],s.lastPressureResidual,s.lastPressureIterations,s.lastChange,(System.nanoTime()-started)*1e-9);log.flush();
                }
            }
        }
        writeOutputs(s,out,(System.nanoTime()-started)*1e-9);
        ResultRenderer.main(new String[]{out.toString()});
        writeHashes(out);
        System.out.println("Completed and rendered: "+out.toAbsolutePath());
    }
    private static PrintWriter writer(Path path)throws IOException{return new PrintWriter(Files.newBufferedWriter(path,StandardCharsets.UTF_8));}
    private static void writeDiagnostics(MacSolver s,PrintWriter out){double[] d=s.diagnostics();out.printf(Locale.ROOT,"%d,%.9f,%.9f,%.9f,%.9f,%.12e,%.12e,%.12e,%d,%.12e,%.12e,%.12e%n",s.step,s.time,s.lastDt,s.lastCfl,d[2],d[0],d[1],s.lastPressureResidual,s.lastPressureIterations,s.lastChange,d[3],d[4]);}
    private static double interpolate(MacSolver s,int i,int j,double height,int component){
        double kk=(height-s.config.zMin)/s.dz-.5;int k=(int)Math.floor(kk);double t=kk-k;
        if(k<0||k+1>=s.nz||!s.isFluid(i,j,k)||!s.isFluid(i,j,k+1))throw new IllegalArgumentException("Slice is not fully inside resolved fluid cells");
        double a=component==0?s.centerU(i,j,k):component==1?s.centerV(i,j,k):component==2?s.centerW(i,j,k):s.pressure[s.cell(i,j,k)];
        double b=component==0?s.centerU(i,j,k+1):component==1?s.centerV(i,j,k+1):component==2?s.centerW(i,j,k+1):s.pressure[s.cell(i,j,k+1)];
        return a+(b-a)*t;
    }
    public static void writeOutputs(MacSolver s,Path out,double elapsed)throws Exception{
        SimulationConfig c=s.config;double[] speeds=new double[s.nxy],vertical=new double[s.nxy];int index=0;
        try(PrintWriter dem=writer(out.resolve("terrain.csv"));PrintWriter slice=writer(out.resolve("slice.csv"))){
            dem.println("ix,iy,x_m,y_m,latitude,longitude,elevation_m");
            slice.println("ix,iy,x_m,y_m,latitude,longitude,terrain_m,z_m,agl_m,u_mps,v_mps,w_mps,speed_mps,pressure_m2ps2");
            for(int j=0;j<s.ny;j++)for(int i=0;i<s.nx;i++){
                double x=s.x(i),y=s.y(j),h=s.ground[j*s.nx+i],z=h+c.sliceAgl,lat=s.terrain.latitude(y),lon=s.terrain.longitude(x);
                double u=interpolate(s,i,j,z,0),v=interpolate(s,i,j,z,1),w=interpolate(s,i,j,z,2),p=interpolate(s,i,j,z,3),speed=Math.sqrt(u*u+v*v+w*w);
                speeds[index]=speed;vertical[index]=w;index++;
                dem.printf(Locale.ROOT,"%d,%d,%.9f,%.9f,%.10f,%.10f,%.9f%n",i,j,x,y,lat,lon,h);
                slice.printf(Locale.ROOT,"%d,%d,%.9f,%.9f,%.10f,%.10f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f%n",i,j,x,y,lat,lon,h,z,c.sliceAgl,u,v,w,speed,p);
            }
        }
        try(PrintWriter section=writer(out.resolve("section.csv"))){
            section.println("ix,iz,x_m,z_m,terrain_m,u_mps,v_mps,w_mps,speed_mps,fluid");int j=s.ny/2;
            for(int k=0;k<s.nz;k++)for(int i=0;i<s.nx;i++){double u=s.centerU(i,j,k),v=s.centerV(i,j,k),w=s.centerW(i,j,k);section.printf(Locale.ROOT,"%d,%d,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%d%n",i,k,s.x(i),s.z(k),s.ground[j*s.nx+i],u,v,w,Math.sqrt(u*u+v*v+w*w),s.isFluid(i,j,k)?1:0);}
        }
        Properties p=new Properties();
        p.setProperty("case_name",c.caseName);p.setProperty("solver","MAC projection, first-order upwind, vertical-line PCG");
        p.setProperty("terrain_source","SRTM-derived Mapzen / Tilezen Skadi (EGM96); DEM epoch 2000, not 2026 water level");
        p.setProperty("interpretation","idealized terrain-flow scenario; no weather observation or calibrated turbulence model");
        p.setProperty("initial_condition","uniform velocity on fluid faces, projected to divergence-free at t=0");
        p.setProperty("boundary_conditions","uniform inflow; zero kinematic pressure at outflow; staircase solid mask; impermeable free-slip top");
        p.setProperty("stationarity","not certified; end_time is a prescribed physical duration");
        p.setProperty("source_repository","https://github.com/Eljah/windmodel");p.setProperty("original_commit","edc83bd433f9528fe38467b541a028369c035d19");
        p.setProperty("terrain_sha256",sha256(Paths.get(c.terrainFile)));
        set(p,"nx",s.nx);set(p,"ny",s.ny);set(p,"nz",s.nz);set(p,"dx_m",s.dx);set(p,"dy_m",s.dy);set(p,"dz_m",s.dz);
        set(p,"center_lat",s.terrain.centerLat);set(p,"center_lon",s.terrain.centerLon);set(p,"wind_speed_mps",c.speed);set(p,"wind_from_deg",c.windFromDegrees);set(p,"wind_to_deg",(c.windFromDegrees+180)%360);
        set(p,"time_s",s.time);set(p,"slice_agl_m",c.sliceAgl);set(p,"nu_m2ps",c.viscosity);set(p,"z_min_m",c.zMin);set(p,"z_max_m",c.zMax);set(p,"steps",s.step);set(p,"wall_time_s",elapsed);
        try(BufferedWriter metadata=Files.newBufferedWriter(out.resolve("metadata.properties"),StandardCharsets.UTF_8)){p.store(metadata,"Windmodel reproducible physical and numerical parameters");}
        Arrays.sort(speeds);Arrays.sort(vertical);double mean=Arrays.stream(speeds).average().orElse(0);double[] d=s.diagnostics();
        try(PrintWriter outJson=writer(out.resolve("summary.json"))){
            outJson.printf(Locale.ROOT,"{\n  \"case\": \"%s\",\n  \"time_s\": %.9f,\n  \"steps\": %d,\n  \"grid\": [%d,%d,%d],\n  \"wind_from_deg\": %.9f,\n  \"wind_speed_mps\": %.9f,\n  \"slice_agl_m\": %.9f,\n  \"slice_speed_min_mps\": %.9f,\n  \"slice_speed_p05_mps\": %.9f,\n  \"slice_speed_mean_mps\": %.9f,\n  \"slice_speed_p50_mps\": %.9f,\n  \"slice_speed_p95_mps\": %.9f,\n  \"slice_speed_max_mps\": %.9f,\n  \"slice_w_min_mps\": %.9f,\n  \"slice_w_max_mps\": %.9f,\n  \"divergence_rms_s1\": %.12e,\n  \"divergence_max_s1\": %.12e,\n  \"relative_net_flux\": %.12e,\n  \"pressure_relative_residual\": %.12e,\n  \"last_step_relative_change\": %.12e,\n  \"wall_time_s\": %.3f,\n  \"forecast\": false,\n  \"stationarity_certified\": false\n}\n",c.caseName,s.time,s.step,s.nx,s.ny,s.nz,c.windFromDegrees,c.speed,c.sliceAgl,speeds[0],quantile(speeds,.05),mean,quantile(speeds,.5),quantile(speeds,.95),speeds[speeds.length-1],vertical[0],vertical[vertical.length-1],d[0],d[1],d[4],s.lastPressureResidual,s.lastChange,elapsed);
        }
        writeVtk(s,out.resolve("volume.vtk"));
    }
    static double quantile(double[] a,double q){double i=q*(a.length-1);int k=(int)i;return a[k]+(a[Math.min(k+1,a.length-1)]-a[k])*(i-k);}
    private static void set(Properties p,String key,int value){p.setProperty(key,Integer.toString(value));}
    private static void set(Properties p,String key,double value){p.setProperty(key,Double.toString(value));}
    public static void writeVtk(MacSolver s,Path path)throws IOException{
        try(PrintWriter out=writer(path)){
            out.println("# vtk DataFile Version 3.0");out.println("Verkhny Uslon idealized flow: SI, x east, y north, z EGM96, pressure p/rho");out.println("ASCII");out.println("DATASET STRUCTURED_POINTS");
            out.printf("DIMENSIONS %d %d %d%n",s.nx,s.ny,s.nz);out.printf(Locale.ROOT,"ORIGIN %.9f %.9f %.9f%n",s.x(0),s.y(0),s.z(0));out.printf(Locale.ROOT,"SPACING %.9f %.9f %.9f%n",s.dx,s.dy,s.dz);out.println("POINT_DATA "+s.n);
            out.println("VECTORS velocity_mps float");for(int k=0;k<s.nz;k++)for(int j=0;j<s.ny;j++)for(int i=0;i<s.nx;i++)out.printf(Locale.ROOT,"%.6g %.6g %.6g%n",s.centerU(i,j,k),s.centerV(i,j,k),s.centerW(i,j,k));
            out.println("SCALARS kinematic_pressure_m2ps2 float 1");out.println("LOOKUP_TABLE default");for(double value:s.pressure)out.printf(Locale.ROOT,"%.6g%n",value);
            out.println("SCALARS fluid_mask int 1");out.println("LOOKUP_TABLE default");for(boolean value:s.fluid)out.println(value?1:0);
        }
    }
    static String sha256(Path path)throws Exception{MessageDigest md=MessageDigest.getInstance("SHA-256");try(java.io.InputStream in=Files.newInputStream(path)){byte[] b=new byte[65536];int read;while((read=in.read(b))>=0)md.update(b,0,read);}StringBuilder out=new StringBuilder();for(byte b:md.digest())out.append(String.format("%02x",b&255));return out.toString();}
    private static void writeHashes(Path out)throws Exception{try(PrintWriter hashes=writer(out.resolve("SHA256SUMS.txt"));Stream<Path> paths=Files.list(out)){for(Path p:(Iterable<Path>)paths.sorted()::iterator)if(Files.isRegularFile(p)&&!p.getFileName().toString().equals("SHA256SUMS.txt"))hashes.println(sha256(p)+"  "+p.getFileName());}}
}
