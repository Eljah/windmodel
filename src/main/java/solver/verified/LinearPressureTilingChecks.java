package solver.verified;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;
import java.util.Random;

/** Bitwise checks and an explicitly bounded pressure-only 264-grid microbenchmark. */
public final class LinearPressureTilingChecks {
    private LinearPressureTilingChecks() { }

    public static void main(String[] args) throws Exception {
        Properties previous=new Properties();
        String[] keys={"wind.compact","wind.mg","wind.mg.interpolation","wind.mg.firstHorizontalFactor","wind.mg.lineTileRows"};
        for(String key:keys)if(System.getProperty(key)!=null)previous.setProperty(key,System.getProperty(key));
        try {
            System.setProperty("wind.compact","true");System.setProperty("wind.mg.interpolation","linear");
            System.setProperty("wind.mg.firstHorizontalFactor","2");
            Terrain terrain=Terrain.load(Path.of("data/uslon-expanded/verkhny_uslon_expanded_dem_133.csv"));
            if(args.length==1&&args[0].equals("--benchmark264")){benchmark(terrain);return;}
            if(args.length!=0)throw new IllegalArgumentException("Usage: LinearPressureTilingChecks [--benchmark264]");
            for(int[] size:new int[][]{{12,10,8},{17,15,9},{35,29,18},{33,25,17}})applyChecks(terrain,size);
            for(int[] size:new int[][]{{17,15,9},{35,29,17},{72,70,64}})solverChecks(terrain,size);
            System.out.println("ALL LINE TILING CHECKS PASSED (bitwise preconditioner and complete solver fields)");
        } finally {
            for(String key:keys)if(previous.getProperty(key)==null)System.clearProperty(key);else System.setProperty(key,previous.getProperty(key));
        }
    }

    private static SimulationConfig config(int[] size){
        SimulationConfig c=new SimulationConfig();c.nx=size[0];c.ny=size[1];c.nz=size[2];
        c.lengthX=22000;c.lengthY=22000;c.zMin=5;c.zMax=725;c.sliceAgl=15;
        c.windFromDegrees=135;c.pressureTolerance=1e-9;c.pressureMaxIterations=10000;
        return c;
    }
    private static LinearPressureMultigrid helper(MacSolver s,int rows){
        System.setProperty("wind.mg.lineTileRows",Integer.toString(rows));
        return new LinearPressureMultigrid(s.nx,s.ny,s.nz,s.fluid,s.connectivity,s.inverseLineDiagonal,s.cx,s.cy,s.cz,2);
    }
    private static void fill(double[] input,int n,int seed){
        Random random=new Random(seed);
        for(int i=0;i<n;i++)input[i]=i%13==0?-0.0:i%17==0?0.0:random.nextDouble()-.5;
    }
    private static void applyChecks(Terrain terrain,int[] size){
        System.setProperty("wind.mg","false");MacSolver s=new MacSolver(config(size),terrain);
        LinearPressureMultigrid original=helper(s,0);double[] input=s.rhs,output=s.preconditioned,expected=s.pressure;
        for(int trial=0;trial<2;trial++){
            if(trial==0)fill(input,s.n,19027);else for(int i=0;i<s.n;i++)input[i]=i%2==0?0.0:-0.0;
            original.apply(input,output);System.arraycopy(output,0,expected,0,s.n);
            for(int rows:new int[]{1,2,4,9,128}){
                LinearPressureMultigrid tiled=helper(s,rows);Arrays.fill(output,Double.NaN);
                tiled.apply(input,output);same(expected,output,s.n,"apply rows="+rows+" trial="+trial);
                // Existing cached coarse corrections must not leak into the next application.
                Arrays.fill(output,Double.NaN);tiled.apply(input,output);
                same(expected,output,s.n,"repeated apply rows="+rows);
            }
        }
        System.out.println("PASS tiled_apply grid="+Arrays.toString(size)+" rows=1,2,4,9,128 random/signed-zero/dirty-output");
    }
    private static MacSolver initialized(Terrain terrain,int[] size,int rows){
        System.setProperty("wind.mg","true");System.setProperty("wind.mg.lineTileRows",Integer.toString(rows));
        MacSolver s=new MacSolver(config(size),terrain);Random random=new Random(77213);
        for(MacSolver.Face face:new MacSolver.Face[]{s.u,s.v,s.w})for(int id=0;id<face.values.length;id++)
            if(face.type[id]==1)face.values[id]+=.2*(random.nextDouble()-.5);
        s.initialize();return s;
    }
    private static void solverChecks(Terrain terrain,int[] size){
        for(int rows:new int[]{1,2,8}){
            MacSolver original=initialized(terrain,size,0),tiled=initialized(terrain,size,rows);
            for(int step=0;step<=3;step++){
                if(step>0){original.advance(.05);tiled.advance(.05);}
                same(original.pressure,tiled.pressure,original.n,"pressure");
                same(original.rhs,tiled.rhs,original.n,"rhs");
                same(original.u.values,tiled.u.values,original.u.values.length,"u");
                same(original.v.values,tiled.v.values,original.v.values.length,"v");
                same(original.w.values,tiled.w.values,original.w.values.length,"w");
                if(original.lastPressureIterations!=tiled.lastPressureIterations
                        ||Double.doubleToRawLongBits(original.lastPressureResidual)!=Double.doubleToRawLongBits(tiled.lastPressureResidual))
                    throw new AssertionError("Pressure convergence history differs");
            }
        }
        System.out.println("PASS tiled_solver grid="+Arrays.toString(size)+" rows=1,2,8 init+3steps complete fields and residuals bitwise");
    }
    private static void benchmark(Terrain terrain){
        System.setProperty("wind.mg","false");MacSolver s=new MacSolver(config(new int[]{264,264,72}),terrain);
        LinearPressureMultigrid original=helper(s,0);fill(s.rhs,s.n,42018);
        for(int i=0;i<3;i++)original.apply(s.rhs,s.preconditioned);
        System.out.println("BENCHMARK pressure-only 264x264x72; same fine matrix/RHS; concurrent production may affect timings");
        System.out.println("tile_rows,baseline_median_s,tiled_median_s,ratio_baseline_over_tiled,bitwise_equal");
        for(int rows:new int[]{1,2,4,8,16})benchmarkCandidate(s,original,rows);
    }
    private static void benchmarkCandidate(MacSolver s,LinearPressureMultigrid original,int rows){
        System.gc();LinearPressureMultigrid tiled=helper(s,rows);
        for(int i=0;i<2;i++)tiled.apply(s.rhs,s.preconditioned);
        double[] base=new double[5],test=new double[5];
        for(int i=0;i<base.length;i++){
            long start=System.nanoTime();original.apply(s.rhs,s.preconditioned);base[i]=(System.nanoTime()-start)*1e-9;
            System.arraycopy(s.preconditioned,0,s.pressure,0,s.n);
            start=System.nanoTime();tiled.apply(s.rhs,s.preconditioned);test[i]=(System.nanoTime()-start)*1e-9;
            same(s.pressure,s.preconditioned,s.n,"benchmark tile "+rows);
        }
        Arrays.sort(base);Arrays.sort(test);
        System.out.printf(Locale.ROOT,"%d,%.9f,%.9f,%.6f,true%n",rows,base[base.length/2],test[test.length/2],base[base.length/2]/test[test.length/2]);
    }
    private static void same(double[] a,double[] b,int count,String label){
        for(int i=0;i<count;i++)if(!Double.isFinite(a[i])||!Double.isFinite(b[i])
                ||Double.doubleToRawLongBits(a[i])!=Double.doubleToRawLongBits(b[i]))
            throw new AssertionError(label+" differs at "+i+": "+Double.toHexString(a[i])+" vs "+Double.toHexString(b[i]));
    }
}
