package solver.verified;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Small real restart/equivalence checks; no production grid or input file is written. */
public final class SolverCheckpointChecks {
    private SolverCheckpointChecks() { }

    public static void main(String[] args) throws Exception {
        String oldCompact=System.getProperty("wind.compact"),oldMg=System.getProperty("wind.mg");
        Path directory=Files.createTempDirectory("wind-checkpoint-check-");
        try {
            System.setProperty("wind.compact","true");System.setProperty("wind.mg","false");
            String terrainSha=hash("explicit synthetic flat checkpoint fixture"),maskSha="";
            MacSolver continuous=initialized(),split=initialized();
            for(int i=0;i<3;i++)continuous.advance(0.02);
            split.advance(0.02);
            Path path=directory.resolve("current.bin");
            SolverCheckpoint.Header saved=SolverCheckpoint.save(path,split,terrainSha,maskSha);
            SolverCheckpoint.Header checked=SolverCheckpoint.inspect(path);
            require(saved.sha256.equals(checked.sha256)&&saved.fileBytes==Files.size(path),"save/inspect differs");
            SimulationConfig extended=config();extended.endTime*=2;extended.output="different-output";
            MacSolver resumed=bare(extended);
            SolverCheckpoint.Header loaded=SolverCheckpoint.load(path,resumed,terrainSha,maskSha);
            sameState(split,resumed);require(loaded.step==1,"wrong saved step");
            for(int i=0;i<2;i++)resumed.advance(0.02);
            sameState(continuous,resumed);
            require(Double.doubleToLongBits(continuous.lastPressureResidual)==Double.doubleToLongBits(resumed.lastPressureResidual),"resumed pressure residual differs");
            System.out.println("PASS checkpoint_resume: continuous 3 steps equals 1 + save/load + 2 bitwise; compact=true, MG=false");

            // An atomic replacement publishes the new completed step, with no accumulated archive.
            SolverCheckpoint.save(path,resumed,terrainSha,maskSha);
            require(SolverCheckpoint.inspect(path).step==3,"replacement did not publish new checkpoint");
            MacSolver target=bare(config());
            String before=stateHash(target);
            Path corrupt=directory.resolve("corrupt.bin");Files.copy(path,corrupt);
            try(RandomAccessFile file=new RandomAccessFile(corrupt.toFile(),"rw")) {
                long offset=file.length()/2;file.seek(offset);int value=file.read();file.seek(offset);file.write(value^1);
            }
            expect("SHA-256",()->SolverCheckpoint.load(corrupt,target,terrainSha,maskSha));
            require(before.equals(stateHash(target)),"corrupt checkpoint changed target before validation");
            Path truncated=directory.resolve("truncated.bin");Files.copy(path,truncated);
            try(RandomAccessFile file=new RandomAccessFile(truncated.toFile(),"rw")){file.setLength(file.length()-13);}
            expect("truncated",()->SolverCheckpoint.load(truncated,target,terrainSha,maskSha));
            require(before.equals(stateHash(target)),"truncated checkpoint changed target");
            expect("fingerprint",()->SolverCheckpoint.load(path,target,hash("different terrain"),maskSha));
            SimulationConfig different=config();different.windFromDegrees=225;final MacSolver wrongPhysics=bare(different);
            expect("fingerprint",()->SolverCheckpoint.load(path,wrongPhysics,terrainSha,maskSha));
            different=config();different.nx=13;final MacSolver wrongGrid=bare(different);
            expect("dimensions",()->SolverCheckpoint.load(path,wrongGrid,terrainSha,maskSha));
            require(SolverCheckpoint.inspect(path).step==3,"rejected load damaged current checkpoint");
            System.out.println("PASS checkpoint_integrity: replacement, corruption, truncation, terrain/physics/grid mismatch; invalid loads leave target unchanged");
            System.out.println("ALL CHECKPOINT CHECKS PASSED");
        } finally {
            restore("wind.compact",oldCompact);restore("wind.mg",oldMg);
            try(Stream<Path> paths=Files.walk(directory)){
                for(Path path:paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList()))Files.deleteIfExists(path);
            }
        }
    }

    private static SimulationConfig config(){
        SimulationConfig c=new SimulationConfig();c.nx=12;c.ny=10;c.nz=8;
        c.lengthX=24;c.lengthY=20;c.zMin=0;c.zMax=16;c.sliceAgl=0.1;
        c.speed=3;c.windFromDegrees=135;c.pressureTolerance=1e-11;c.pressureMaxIterations=4000;
        return c;
    }
    private static MacSolver bare(SimulationConfig c){return new MacSolver(c,Terrain.flat(-12,12,-10,10,1.1));}
    private static MacSolver initialized(){
        MacSolver s=bare(config());Random random=new Random(920218);
        for(MacSolver.Face f:new MacSolver.Face[]{s.u,s.v,s.w})for(int id=0;id<f.values.length;id++)
            if(f.type[id]==1)f.values[id]+=0.2*(random.nextDouble()-0.5);
        s.initialize();return s;
    }
    private static void sameState(MacSolver a,MacSolver b){
        require(Arrays.equals(a.pressure,b.pressure)&&Arrays.equals(a.u.values,b.u.values)
                &&Arrays.equals(a.v.values,b.v.values)&&Arrays.equals(a.w.values,b.w.values),"restored full field differs");
        require(a.step==b.step&&Double.doubleToLongBits(a.time)==Double.doubleToLongBits(b.time)
                &&Double.doubleToLongBits(a.lastDt)==Double.doubleToLongBits(b.lastDt)
                &&Double.doubleToLongBits(a.lastCfl)==Double.doubleToLongBits(b.lastCfl),"restored time/step state differs");
    }
    private static String stateHash(MacSolver s)throws Exception{
        MessageDigest md=MessageDigest.getInstance("SHA-256");byte[] bytes=new byte[8];
        for(double[] values:new double[][]{s.pressure,s.u.values,s.v.values,s.w.values,new double[]{s.time,s.step,s.lastDt,s.lastCfl}})
            for(double value:values){long bits=Double.doubleToLongBits(value);for(int k=0;k<8;k++)bytes[k]=(byte)(bits>>>(k*8));md.update(bytes);}
        return hex(md.digest());
    }
    private static String hash(String text)throws Exception{return hex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
    private static String hex(byte[] bytes){StringBuilder s=new StringBuilder();for(byte b:bytes)s.append(String.format("%02x",b&255));return s.toString();}
    private static void require(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    private static void restore(String key,String value){if(value==null)System.clearProperty(key);else System.setProperty(key,value);}
    @FunctionalInterface private interface CheckedAction{void run()throws Exception;}
    private static void expect(String text,CheckedAction action)throws Exception{
        try{action.run();}catch(IOException ex){if(ex.getMessage()!=null&&ex.getMessage().contains(text))return;throw new AssertionError("Unexpected rejection",ex);}
        throw new AssertionError("Invalid checkpoint accepted; expected "+text);
    }
}
