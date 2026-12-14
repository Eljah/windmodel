package solver.verified;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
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
        try(FileChannel channel=FileChannel.open(out.resolve(".case.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE)){
            FileLock acquired;
            try{acquired=channel.tryLock();}catch(OverlappingFileLockException busy){acquired=null;}
            if(acquired==null){System.out.println("Already running: case lock is held for "+out.toAbsolutePath());System.exit(76);return;}
            try(FileLock held=acquired){run(configPath,c,out);}
        }
    }
    private static void run(Path configPath,SimulationConfig c,Path out)throws Exception{
        Path checkpoint=out.resolve("state.checkpoint");
        Path checkpointRequest=out.resolve("checkpoint.request"),pauseRequest=out.resolve("pause.request");
        int checkpointEvery=Integer.getInteger("wind.checkpoint.every",0),checkpointFirst=Integer.getInteger("wind.checkpoint.first",3);
        if(checkpointEvery<0||checkpointFirst<0)throw new IllegalArgumentException("Checkpoint intervals must be nonnegative");
        boolean resume=Boolean.getBoolean("wind.resume")&&Files.isRegularFile(checkpoint);
        if(Files.exists(out.resolve("COMPLETED"))||(Files.exists(out.resolve("summary.json"))&&!resume))throw new IOException("Completed output exists; choose a new output directory: "+out);
        Files.copy(configPath,out.resolve("case.properties"),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Terrain terrain=Terrain.load(Paths.get(c.terrainFile));MacSolver s=new MacSolver(c,terrain);
        long started=System.nanoTime();
        String checkpointTerrainHash="",checkpointWaterHash="";
        SolverCheckpoint.Header checkpointHeader=null;
        if(checkpointEvery>0||resume){checkpointTerrainHash=sha256(Paths.get(c.terrainFile));if(!c.waterMaskFile.isEmpty())checkpointWaterHash=sha256(Paths.get(c.waterMaskFile));}
        System.out.printf("Case %s | %dx%dx%d | from %.1f deg, speed %.2f m/s | dxyz %.3f %.3f %.3f m%n",c.caseName,s.nx,s.ny,s.nz,c.windFromDegrees,c.speed,s.dx,s.dy,s.dz);
        if(resume){
            checkpointHeader=SolverCheckpoint.load(checkpoint,s,checkpointTerrainHash,checkpointWaterHash);
            if(s.time>c.endTime+1e-9)throw new IOException("Checkpoint time exceeds the requested end time; cannot rewind a saved flow state");
            Path oldLog=out.resolve("diagnostics.csv");
            if(Files.exists(oldLog))Files.move(oldLog,out.resolve("diagnostics-before-resume-"+System.currentTimeMillis()+".csv"));
            Files.writeString(out.resolve("RESUMED"),"step="+s.step+"\ntime_s="+s.time+"\n",StandardCharsets.UTF_8);
            System.out.printf("Resumed validated checkpoint: step=%d t=%.9f s%n",s.step,s.time);
        }else s.initialize();
        Files.deleteIfExists(out.resolve("PAUSED"));
        System.out.printf("Initialized: pressure residual=%.3e, iterations=%d, elapsed=%.1f s%n",s.lastPressureResidual,s.lastPressureIterations,(System.nanoTime()-started)*1e-9);
        writeProgress(s,out,"running",started,checkpointHeader);
        try(PrintWriter log=writer(out.resolve("diagnostics.csv"))){
            log.println("step,time_s,dt_s,cfl,max_speed_mps,div_rms_s1,div_max_s1,poisson_rel_residual,poisson_iterations,relative_change,kinetic_energy_j,mass_imbalance_fraction");
            writeDiagnostics(s,log,s.diagnostics());log.flush();
            while(s.time<c.endTime-1e-9){
                if(s.step>=c.maxSteps)throw new ArithmeticException("Maximum steps reached before physical end time");
                double dt=Math.min(s.stableDt(),c.endTime-s.time);s.advance(dt);
                boolean pause=Files.isRegularFile(pauseRequest),requested=Files.isRegularFile(checkpointRequest);
                if(pause||requested||(checkpointEvery>0&&(s.step==checkpointFirst||s.step%checkpointEvery==0||s.time>=c.endTime-1e-9))){
                    if(checkpointTerrainHash.isEmpty()){
                        checkpointTerrainHash=sha256(Paths.get(c.terrainFile));
                        if(!c.waterMaskFile.isEmpty())checkpointWaterHash=sha256(Paths.get(c.waterMaskFile));
                    }
                    long checkpointStarted=System.nanoTime();
                    checkpointHeader=SolverCheckpoint.save(checkpoint,s,checkpointTerrainHash,checkpointWaterHash);
                    System.out.printf("Checkpoint saved: step=%d t=%.9f s bytes=%d wall=%.1f s%n",s.step,s.time,Files.size(checkpoint),(System.nanoTime()-checkpointStarted)*1e-9);
                    Files.deleteIfExists(checkpointRequest);
                    writeProgress(s,out,"running",started,checkpointHeader);
                }
                if(s.step%c.outputEvery==0||s.time>=c.endTime-1e-9||pause){
                    double[] d=s.diagnostics();writeDiagnostics(s,log,d);System.out.printf("step=%d t=%.2f s dt=%.3f CFL=%.3f |V|max=%.3f divRMS=%.3e residual=%.2e CG=%d change=%s elapsed=%.1f s%n",s.step,s.time,dt,s.lastCfl,d[2],d[0],s.lastPressureResidual,s.lastPressureIterations,Double.isFinite(s.lastChange)?String.format(Locale.ROOT,"%.3e",s.lastChange):"not-recorded",(System.nanoTime()-started)*1e-9);log.flush();
                    writeProgress(s,out,"running",started,checkpointHeader);
                }
                if(pause){
                    atomicText(out.resolve("PAUSED"),"step="+s.step+"\ntime_s="+s.time+"\ncheckpoint_sha256="+checkpointHeader.sha256+"\n");
                    Files.deleteIfExists(pauseRequest);
                    writeProgress(s,out,"paused",started,checkpointHeader);
                    System.out.printf("Paused after a verified checkpoint: step=%d t=%.9f s%n",s.step,s.time);
                    // The parent distinguishes an intentional resumable pause from failure.
                    System.exit(75);
                }
            }
        }
        writeProgress(s,out,"exporting",started,checkpointHeader);
        s.releaseTransientBuffersForExport();System.gc();
        writeOutputs(s,out,(System.nanoTime()-started)*1e-9);
        if(c.renderResults)ResultRenderer.main(new String[]{out.toString()});
        // A completed exported case can be reproduced from its recorded inputs;
        // retain the large recovery file only while computation/export is incomplete.
        writeNumericalManifest(out);
        writeHashes(out);
        atomicText(out.resolve("COMPLETED"),"case="+c.caseName+"\ntime_s="+s.time+"\nnumerical_manifest_sha256="+sha256(out.resolve("NUMERICAL_SHA256SUMS.txt"))+"\nchild_manifest_sha256="+sha256(out.resolve("SHA256SUMS.txt"))+"\n");
        Files.deleteIfExists(checkpoint);
        writeProgress(s,out,"completed",started,null);
        System.out.println("Completed: "+out.toAbsolutePath());
    }
    private static void atomicText(Path path,String text)throws IOException{
        Path temporary=path.resolveSibling(path.getFileName()+".tmp");
        Files.writeString(temporary,text,StandardCharsets.UTF_8);
        Files.move(temporary,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
    private static void writeProgress(MacSolver s,Path out,String status,long started,SolverCheckpoint.Header checkpoint)throws IOException{
        String text=String.format(Locale.ROOT,"{\n  \"status\": \"%s\",\n  \"updated_utc\": \"%s\",\n  \"direction_from_deg\": %.9f,\n  \"grid\": [%d,%d,%d],\n  \"step\": %d,\n  \"physical_time_s\": %.9f,\n  \"target_time_s\": %.9f,\n  \"fraction_of_direction_time\": %.12f,\n  \"last_dt_s\": %.9f,\n  \"last_cfl\": %.9f,\n  \"pressure_relative_residual\": %.12e,\n  \"wall_time_current_segment_s\": %.3f,\n  \"checkpoint_step\": %s,\n  \"checkpoint_time_s\": %s\n}\n",status,java.time.Instant.now(),s.config.windFromDegrees,s.nx,s.ny,s.nz,s.step,s.time,s.config.endTime,s.time/s.config.endTime,s.lastDt,s.lastCfl,s.lastPressureResidual,(System.nanoTime()-started)*1e-9,checkpoint==null?"null":Integer.toString(checkpoint.step),checkpoint==null?"null":Double.toString(checkpoint.time));
        atomicText(out.resolve("progress.json"),text);
    }
    private static void writeNumericalManifest(Path out)throws Exception{
        StringBuilder text=new StringBuilder();
        String[] names={"case.properties","metadata.properties","diagnostics.csv","summary.json","terrain.csv","slice.csv","section.csv","mast-water.csv","mast-summary.json","expanded-batch.properties","levels.bin"};
        for(String name:names){Path file=out.resolve(name);if(Files.isRegularFile(file))text.append(sha256(file)).append("  ").append(name).append('\n');}
        atomicText(out.resolve("NUMERICAL_SHA256SUMS.txt"),text.toString());
    }
    private static PrintWriter writer(Path path)throws IOException{
        return new PrintWriter(Files.newBufferedWriter(path,StandardCharsets.UTF_8)){
            @Override public void close(){
                super.close();
                if(super.checkError())throw new java.io.UncheckedIOException("Output write failed: "+path,new IOException("PrintWriter reported an output error"));
            }
        };
    }
    private static void writeDiagnostics(MacSolver s,PrintWriter out,double[] d){out.printf(Locale.ROOT,"%d,%.9f,%.9f,%.9f,%.9f,%.12e,%.12e,%.12e,%d,%s,%.12e,%.12e%n",s.step,s.time,s.lastDt,s.lastCfl,d[2],d[0],d[1],s.lastPressureResidual,s.lastPressureIterations,Double.isFinite(s.lastChange)?String.format(Locale.ROOT,"%.12e",s.lastChange):"",d[3],d[4]);}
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
        p.setProperty("case_name",c.caseName);p.setProperty("solver","MAC projection, first-order upwind, PCG");
        p.setProperty("pressure_preconditioner",s.pressurePreconditioner());
        p.setProperty("compact_memory",Boolean.toString(s.compactMemory));
        set(p,"worker_threads",GridThreads.THREADS);
        for(String key:System.getProperties().stringPropertyNames())if(key.startsWith("wind."))p.setProperty("runtime."+key,System.getProperty(key));
        p.setProperty("terrain_source","SRTM-derived Mapzen / Tilezen Skadi (EGM96); DEM epoch 2000, not 2026 water level");
        p.setProperty("interpretation","idealized terrain-flow scenario; no weather observation or calibrated turbulence model");
        p.setProperty("initial_condition","uniform velocity on fluid faces, projected to divergence-free at t=0");
        p.setProperty("boundary_conditions","uniform inflow; zero kinematic pressure at outflow; staircase solid mask; impermeable free-slip top");
        p.setProperty("stationarity","not certified; end_time is a prescribed physical duration");
        p.setProperty("resumed_from_checkpoint",Boolean.toString(Files.exists(out.resolve("RESUMED"))));
        p.setProperty("wall_time_scope","current process segment; see preserved diagnostic logs if resumed");
        p.setProperty("velocity_change_diagnostic",Boolean.getBoolean("wind.compact")?"not recorded: former velocity buffers reused for pressure scratch":"full-volume relative change");
        set(p,"diagnostics_every_steps",c.outputEvery);
        p.setProperty("source_repository","https://github.com/Eljah/windmodel");p.setProperty("original_commit","edc83bd433f9528fe38467b541a028369c035d19");
        p.setProperty("terrain_sha256",sha256(Paths.get(c.terrainFile)));
        set(p,"nx",s.nx);set(p,"ny",s.ny);set(p,"nz",s.nz);set(p,"dx_m",s.dx);set(p,"dy_m",s.dy);set(p,"dz_m",s.dz);
        set(p,"center_lat",s.terrain.centerLat);set(p,"center_lon",s.terrain.centerLon);set(p,"wind_speed_mps",c.speed);set(p,"wind_from_deg",c.windFromDegrees);set(p,"wind_to_deg",(c.windFromDegrees+180)%360);
        set(p,"time_s",s.time);set(p,"slice_agl_m",c.sliceAgl);set(p,"nu_m2ps",c.viscosity);set(p,"z_min_m",c.zMin);set(p,"z_max_m",c.zMax);set(p,"steps",s.step);set(p,"wall_time_s",elapsed);
        if(!Double.isNaN(c.mastHeight)){
            set(p,"mast_height_m",c.mastHeight);set(p,"water_level_m",c.waterLevel);set(p,"mast_plane_z_m",c.waterLevel+c.mastHeight);
            set(p,"water_mask_max_terrain_m",c.waterMaskMaxTerrain);
            p.setProperty("water_mask_method",c.waterMaskFile.isEmpty()
                ? "Largest 4-connected DEM-threshold component; approximate historic water extent"
                : "Largest 4-connected intersection of WorldCover water and DEM terrain <= threshold; fixed Volga datum, Kaban lakes excluded");
            if(!c.waterMaskFile.isEmpty()) {
                p.setProperty("water_mask_file",c.waterMaskFile);
                p.setProperty("water_mask_sha256",sha256(Paths.get(c.waterMaskFile)));
                set(p,"water_mask_nx",c.waterMaskNx);set(p,"water_mask_ny",c.waterMaskNy);
            }
            writeMastPlane(s,out);
        }
        try(BufferedWriter metadata=Files.newBufferedWriter(out.resolve("metadata.properties"),StandardCharsets.UTF_8)){p.store(metadata,"Windmodel reproducible physical and numerical parameters");}
        Arrays.sort(speeds);Arrays.sort(vertical);double mean=Arrays.stream(speeds).average().orElse(0);double[] d=s.diagnostics();
        try(PrintWriter outJson=writer(out.resolve("summary.json"))){
            outJson.printf(Locale.ROOT,"{\n  \"case\": \"%s\",\n  \"time_s\": %.9f,\n  \"steps\": %d,\n  \"grid\": [%d,%d,%d],\n  \"wind_from_deg\": %.9f,\n  \"wind_speed_mps\": %.9f,\n  \"slice_agl_m\": %.9f,\n  \"slice_speed_min_mps\": %.9f,\n  \"slice_speed_p05_mps\": %.9f,\n  \"slice_speed_mean_mps\": %.9f,\n  \"slice_speed_p50_mps\": %.9f,\n  \"slice_speed_p95_mps\": %.9f,\n  \"slice_speed_max_mps\": %.9f,\n  \"slice_w_min_mps\": %.9f,\n  \"slice_w_max_mps\": %.9f,\n  \"divergence_rms_s1\": %.12e,\n  \"divergence_max_s1\": %.12e,\n  \"relative_net_flux\": %.12e,\n  \"pressure_relative_residual\": %.12e,\n  \"last_step_relative_change\": %s,\n  \"wall_time_s\": %.3f,\n  \"forecast\": false,\n  \"stationarity_certified\": false\n}\n",c.caseName,s.time,s.step,s.nx,s.ny,s.nz,c.windFromDegrees,c.speed,c.sliceAgl,speeds[0],quantile(speeds,.05),mean,quantile(speeds,.5),quantile(speeds,.95),speeds[speeds.length-1],vertical[0],vertical[vertical.length-1],d[0],d[1],d[4],s.lastPressureResidual,Double.isFinite(s.lastChange)?String.format(Locale.ROOT,"%.12e",s.lastChange):"null",elapsed);
        }
        if(Boolean.getBoolean("wind.levels"))writeLevels(s,out);
        if(c.exportVolume)writeVtk(s,out.resolve("volume.vtk"));
    }
    /** Fixed altitude over the DEM water level, independently of small shore-cell DEM deviations. */
    /** Big-endian, level-major, south to north, then west to east. */
    private static void writeLevels(MacSolver s,Path out)throws IOException {
        int[] levels={15,30,50,100,200};
        try(java.io.DataOutputStream bin=new java.io.DataOutputStream(new java.io.BufferedOutputStream(
                Files.newOutputStream(out.resolve("levels.bin"))))){
            bin.writeInt(0x574e4431);
            bin.writeInt(s.nx);bin.writeInt(s.ny);bin.writeInt(levels.length);
            bin.writeDouble(s.config.windFromDegrees);bin.writeDouble(s.time);
            for(int height:levels)bin.writeInt(height);
            for(double h:s.ground)bin.writeFloat((float)h);
            for(int above:levels)for(int j=0;j<s.ny;j++)for(int i=0;i<s.nx;i++){
                double z=s.ground[j*s.nx+i]+above;
                if(z>s.config.zMax-s.dz/2)throw new IOException("Level outside domain");
                for(int component=0;component<3;component++){
                    float v=(float)interpolate(s,i,j,z,component);
                    if(!Float.isFinite(v))throw new IOException("Invalid AGL velocity");
                    bin.writeFloat(v);
                }
            }
        }
    }
    private static void writeMastPlane(MacSolver s,Path out)throws IOException{
        SimulationConfig c=s.config;double z=c.waterLevel+c.mastHeight;
        boolean[] mask=mastWaterMask(s);
        double[] horizontal=new double[s.nxy];int count=0;double minW=Double.POSITIVE_INFINITY,maxW=Double.NEGATIVE_INFINITY;
        try(PrintWriter csv=writer(out.resolve("mast-water.csv"))){
            csv.println("ix,iy,x_m,y_m,latitude,longitude,terrain_m,z_m,agl_m,u_mps,v_mps,w_mps,speed_mps,pressure_m2ps2,horizontal_speed_mps,water_mask");
            for(int j=0;j<s.ny;j++)for(int i=0;i<s.nx;i++){
                double x=s.x(i),y=s.y(j),h=s.ground[j*s.nx+i];boolean water=mask[j*s.nx+i];
                double u=Double.NaN,v=Double.NaN,w=Double.NaN,p=Double.NaN,speed=Double.NaN,hs=Double.NaN;
                if(water){
                    u=interpolate(s,i,j,z,0);v=interpolate(s,i,j,z,1);w=interpolate(s,i,j,z,2);p=interpolate(s,i,j,z,3);
                    hs=Math.hypot(u,v);speed=Math.sqrt(u*u+v*v+w*w);horizontal[count++]=hs;minW=Math.min(minW,w);maxW=Math.max(maxW,w);
                }
                csv.printf(Locale.ROOT,"%d,%d,%.9f,%.9f,%.10f,%.10f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%d%n",i,j,x,y,s.terrain.latitude(y),s.terrain.longitude(x),h,z,z-h,u,v,w,speed,p,hs,water?1:0);
            }
        }
        if(count==0)throw new IllegalArgumentException("The DEM water mask contains no cells");
        double[] sorted=Arrays.copyOf(horizontal,count);Arrays.sort(sorted);
        try(PrintWriter json=writer(out.resolve("mast-summary.json"))){
            json.printf(Locale.ROOT,"{\n  \"mast_height_m\": %.9f,\n  \"water_level_m\": %.9f,\n  \"plane_z_m\": %.9f,\n  \"water_mask_max_terrain_m\": %.9f,\n  \"water_cells\": %d,\n  \"horizontal_speed_min_mps\": %.9f,\n  \"horizontal_speed_mean_mps\": %.9f,\n  \"horizontal_speed_p05_mps\": %.9f,\n  \"horizontal_speed_p50_mps\": %.9f,\n  \"horizontal_speed_p95_mps\": %.9f,\n  \"horizontal_speed_max_mps\": %.9f,\n  \"vertical_speed_min_mps\": %.9f,\n  \"vertical_speed_max_mps\": %.9f\n}\n",c.mastHeight,c.waterLevel,z,c.waterMaskMaxTerrain,count,sorted[0],Arrays.stream(sorted).average().orElseThrow(IllegalStateException::new),quantile(sorted,.05),quantile(sorted,.5),quantile(sorted,.95),sorted[count-1],minW,maxW);
        }
    }
    /** Excludes isolated low-DEM cells; this is an approximate water mask, not surveyed hydrography. */
    static boolean[] mastWaterMask(MacSolver s){
        boolean[] eligible=new boolean[s.nxy];byte[] external=null;
        if(!s.config.waterMaskFile.isEmpty()) {
            try {external=Files.readAllBytes(Paths.get(s.config.waterMaskFile));}
            catch(IOException e){throw new IllegalArgumentException("Cannot read explicit water mask",e);}
            if(external.length!=(long)s.config.waterMaskNx*s.config.waterMaskNy)
                throw new IllegalArgumentException("Water mask byte count does not match declared dimensions");
            for(byte b:external)if(b!=0&&b!=1)throw new IllegalArgumentException("Expected binary 0/1 water mask");
        }
        for(int j=0;j<s.ny;j++)for(int i=0;i<s.nx;i++) {
            boolean water=true;
            if(external!=null) {
                int mi=Math.min(s.config.waterMaskNx-1,(int)((i+.5)*s.config.waterMaskNx/s.nx));
                int mj=Math.min(s.config.waterMaskNy-1,(int)((j+.5)*s.config.waterMaskNy/s.ny));
                water=external[mj*s.config.waterMaskNx+mi]!=0;
            }
            eligible[j*s.nx+i]=water&&s.ground[j*s.nx+i]<=s.config.waterMaskMaxTerrain;
        }
        boolean[] visited=new boolean[s.nxy],best=new boolean[s.nxy];int[] queue=new int[s.nxy];int largest=0;
        for(int seed=0;seed<s.nxy;seed++){
            if(visited[seed]||!eligible[seed])continue;
            int head=0,tail=0;queue[tail++]=seed;visited[seed]=true;
            while(head<tail){
                int id=queue[head++],i=id%s.nx,j=id/s.nx;
                int[] neighbors={i>0?id-1:-1,i+1<s.nx?id+1:-1,j>0?id-s.nx:-1,j+1<s.ny?id+s.nx:-1};
                for(int q:neighbors)if(q>=0&&!visited[q]&&eligible[q]){visited[q]=true;queue[tail++]=q;}
            }
            if(tail>largest){Arrays.fill(best,false);for(int a=0;a<tail;a++)best[queue[a]]=true;largest=tail;}
        }
        return best;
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
    private static void writeHashes(Path out)throws Exception{try(PrintWriter hashes=writer(out.resolve("SHA256SUMS.txt"));Stream<Path> paths=Files.list(out)){for(Path p:(Iterable<Path>)paths.sorted()::iterator){String name=p.getFileName().toString();if(Files.isRegularFile(p)&&!name.equals(".case.lock")&&!name.equals("SHA256SUMS.txt")&&!name.equals("progress.json")&&!name.endsWith(".tmp")&&!name.endsWith(".request")&&!name.startsWith("state.checkpoint"))hashes.println(sha256(p)+"  "+p.getFileName());}}}
}

