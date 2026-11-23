package solver.verified;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Read-only checkpoint probe: no initialize(), export, checkpoint replacement,
 * or ordinary COMPLETED marker. Its sole output is a new JSON report. */
public final class CheckpointStepProbe {
    private static final int BUFFER_BYTES=1024*1024;
    private CheckpointStepProbe() { }

    public static void main(String[] args) throws Exception {
        if(args.length==1&&"--help".equals(args[0])){
            System.out.println("CheckpointStepProbe CONFIG CHECKPOINT OUTPUT_JSON [STEPS=5]");return;
        }
        if(args.length<3||args.length>4)throw new IllegalArgumentException("Expected CONFIG CHECKPOINT OUTPUT_JSON [STEPS=5]");
        int requested=args.length==4?Integer.parseInt(args[3]):5;
        if(requested<0)throw new IllegalArgumentException("STEPS must be nonnegative");
        Path configPath=Path.of(args[0]).toAbsolutePath().normalize();
        Path checkpoint=Path.of(args[1]).toAbsolutePath().normalize();
        Path output=Path.of(args[2]).toAbsolutePath().normalize();
        // CREATE_NEW is the ownership boundary: never replace a previous result,
        // even after failure. The caller must supply an existing parent directory.
        Files.createFile(output);
        Map<String,Object> report=new LinkedHashMap<>();List<Object> steps=new ArrayList<>();
        long began=System.nanoTime();MacSolver solver=null;
        report.put("execution_kind","checkpoint_step_probe");report.put("status","running");
        report.put("started_utc",Instant.now().toString());report.put("config_file",configPath.toString());
        report.put("checkpoint_file",checkpoint.toString());report.put("requested_steps",requested);report.put("steps",steps);
        Map<String,Object> flags=new TreeMap<>();
        for(String name:System.getProperties().stringPropertyNames())if(name.startsWith("wind."))flags.put(name,System.getProperty(name));
        report.put("runtime_flags",flags);report.put("java_version",System.getProperty("java.version"));
        report.put("worker_threads",GridThreads.THREADS);report.put("available_processors",Runtime.getRuntime().availableProcessors());
        try {
            mark(output,report,"loading_inputs",began,null);
            SimulationConfig c=SimulationConfig.load(configPath);
            report.put("config_sha256",fileSha(configPath));report.put("case_name",c.caseName);
            report.put("grid",new int[]{c.nx,c.ny,c.nz});report.put("configured_end_time_s",c.endTime);
            String terrainSha=fileSha(Path.of(c.terrainFile));
            String maskSha=c.waterMaskFile.isEmpty()?"":fileSha(Path.of(c.waterMaskFile));
            report.put("terrain_sha256",terrainSha);report.put("water_mask_sha256",maskSha);
            Terrain terrain=Terrain.load(Path.of(c.terrainFile));
            mark(output,report,"constructing_solver",began,null);
            solver=new MacSolver(c,terrain);
            mark(output,report,"restoring_checkpoint",began,solver);
            long restoreStart=System.nanoTime();
            SolverCheckpoint.Header h=SolverCheckpoint.load(checkpoint,solver,terrainSha,maskSha);
            report.put("checkpoint_restore_wall_s",seconds(restoreStart));
            report.put("checkpoint_input_sha256",h.sha256);report.put("checkpoint_bytes",h.fileBytes);
            report.put("checkpoint_sha_definition","SHA-256 of checkpoint header and payload; excludes the final 32-byte checksum footer");
            report.put("start_step",solver.step);report.put("start_time_s",solver.time);
            if(solver.time>c.endTime+1e-9)throw new IOException("Checkpoint time exceeds configured end time");
            mark(output,report,"stepping",began,solver);
            for(int i=0;i<requested&&solver.time<c.endTime-1e-9;i++){
                if(solver.step>=c.maxSteps)throw new ArithmeticException("Configured maximum steps reached during checkpoint probe");
                long before=System.nanoTime();
                double dt=Math.min(solver.stableDt(),c.endTime-solver.time);
                solver.advance(dt);
                Map<String,Object> row=new LinkedHashMap<>();
                row.put("step",solver.step);row.put("time_s",solver.time);row.put("dt_s",solver.lastDt);
                row.put("wall_s",seconds(before));row.put("cfl",solver.lastCfl);
                row.put("pressure_iterations",solver.lastPressureIterations);row.put("pressure_relative_residual",solver.lastPressureResidual);
                row.put("heap_used_bytes",heapUsed());steps.add(row);
                mark(output,report,"stepping",began,solver);
                System.out.printf(java.util.Locale.ROOT,"CHECKPOINT PROBE step=%d t=%.9f s wall=%.3f s CG=%d residual=%.3e%n",solver.step,solver.time,row.get("wall_s"),solver.lastPressureIterations,solver.lastPressureResidual);
                System.out.flush();
            }
            report.put("executed_steps",steps.size());report.put("configured_end_time_reached",solver.time>=c.endTime-1e-9);
            mark(output,report,"hashing_fields",began,solver);
            long hashStart=System.nanoTime();hashFields(solver,report);
            report.put("field_hash_wall_s",seconds(hashStart));report.put("status","complete");
            mark(output,report,"complete",began,solver);
        }catch(Throwable error){
            report.put("status","failed");report.put("failure",error.getClass().getName()+": "+error.getMessage());
            try{mark(output,report,"failed",began,solver);}catch(Throwable reporting){error.addSuppressed(reporting);}
            if(error instanceof Exception)throw (Exception)error;if(error instanceof Error)throw (Error)error;
            throw new RuntimeException(error);
        }
    }

    private static void hashFields(MacSolver s,Map<String,Object> report){
        MessageDigest combined=digest();ByteBuffer buffer=ByteBuffer.allocate(BUFFER_BYTES).order(ByteOrder.BIG_ENDIAN);
        Map<String,Object> fields=new LinkedHashMap<>();String[] names={"pressure","u","v","w"};
        double[][] arrays={s.pressure,s.u.values,s.v.values,s.w.values};
        for(int a=0;a<arrays.length;a++){
            MessageDigest individual=digest();double[] values=arrays[a];
            for(int offset=0;offset<values.length;){
                int count=Math.min(values.length-offset,BUFFER_BYTES/8);buffer.clear();
                for(int i=0;i<count;i++)buffer.putLong(Double.doubleToRawLongBits(values[offset+i]));
                individual.update(buffer.array(),0,count*8);combined.update(buffer.array(),0,count*8);offset+=count;
            }
            Map<String,Object> field=new LinkedHashMap<>();field.put("length",values.length);field.put("sha256",hex(individual.digest()));fields.put(names[a],field);
        }
        report.put("fields",fields);report.put("fields_sha256",hex(combined.digest()));
        report.put("fields_sha_definition","SHA-256 of complete pressure,u,v,w arrays concatenated in that order; raw IEEE-754 binary64 bits, big-endian, storage index increasing, without headers or padding");
        report.put("hash_buffer_bytes",BUFFER_BYTES);
    }
    private static String fileSha(Path path)throws IOException{
        MessageDigest sha=digest();byte[] buffer=new byte[65536];
        try(InputStream in=Files.newInputStream(path)){for(int n;(n=in.read(buffer))!=-1;)sha.update(buffer,0,n);}
        return hex(sha.digest());
    }
    private static MessageDigest digest(){try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}}
    private static String hex(byte[] value){StringBuilder b=new StringBuilder(value.length*2);for(byte v:value)b.append(Character.forDigit((v>>>4)&15,16)).append(Character.forDigit(v&15,16));return b.toString();}
    private static double seconds(long start){return (System.nanoTime()-start)*1e-9;}
    private static long heapUsed(){Runtime r=Runtime.getRuntime();return r.totalMemory()-r.freeMemory();}
    private static void mark(Path output,Map<String,Object> report,String phase,long began,MacSolver s)throws IOException{
        report.put("phase",phase);report.put("updated_utc",Instant.now().toString());report.put("wall_s",seconds(began));
        long heap=heapUsed();Object old=report.get("heap_peak_observed_bytes");
        report.put("heap_peak_observed_bytes",Math.max(old==null?0:((Number)old).longValue(),heap));report.put("heap_used_bytes",heap);
        report.put("heap_committed_bytes",Runtime.getRuntime().totalMemory());report.put("heap_max_bytes",Runtime.getRuntime().maxMemory());
        if(s!=null){report.put("end_step",s.step);report.put("end_time_s",s.time);}
        Path temp=Files.createTempFile(output.getParent(),output.getFileName().toString()+".partial-",".tmp");
        try{Files.writeString(temp,json(report)+"\n",StandardCharsets.UTF_8,StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(temp,output,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(temp);}
    }
    private static String json(Object value){
        if(value==null)return "null";
        if(value instanceof Number){if(value instanceof Double&&!Double.isFinite((Double)value))return "null";return value.toString();}
        if(value instanceof Boolean)return value.toString();
        if(value instanceof Map){StringBuilder b=new StringBuilder("{");boolean first=true;for(Map.Entry<?,?> e:((Map<?,?>)value).entrySet()){if(!first)b.append(',');first=false;b.append(json(e.getKey().toString())).append(':').append(json(e.getValue()));}return b.append('}').toString();}
        if(value instanceof Iterable){StringBuilder b=new StringBuilder("[");boolean first=true;for(Object x:(Iterable<?>)value){if(!first)b.append(',');first=false;b.append(json(x));}return b.append(']').toString();}
        if(value instanceof int[]){StringBuilder b=new StringBuilder("[");for(int n:(int[])value){if(b.length()>1)b.append(',');b.append(n);}return b.append(']').toString();}
        StringBuilder b=new StringBuilder("\"");for(char c:value.toString().toCharArray()){
            if(c=='\"'||c=='\\')b.append('\\').append(c);else if(c<32)b.append(String.format(java.util.Locale.ROOT,"\\u%04x",(int)c));else b.append(c);
        }return b.append('\"').toString();
    }
}
