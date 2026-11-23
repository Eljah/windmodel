package solver.verified;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Properties;
import java.util.Random;

/** Direct P/P^T and complete-flow equivalence for the optional plane specialization. */
public final class LinearPressureRegularPlaneChecks {
    private LinearPressureRegularPlaneChecks() { }

    public static void main(String[] args) throws Exception {
        String[] keys={"wind.compact","wind.mg","wind.mg.interpolation","wind.mg.firstHorizontalFactor",
                "wind.mg.lineTileRows","wind.mg.regularPlanes"};
        Properties previous=new Properties();for(String key:keys)if(System.getProperty(key)!=null)previous.setProperty(key,System.getProperty(key));
        try {
            System.setProperty("wind.compact","true");System.setProperty("wind.mg.interpolation","linear");
            System.setProperty("wind.mg.firstHorizontalFactor","2");
            Terrain terrain=Terrain.load(Path.of("data/uslon-expanded/verkhny_uslon_expanded_dem_133.csv"));
            for(int[] size:new int[][]{{17,15,9},{35,29,18},{33,25,17}})
                for(int factor:new int[]{2,4})transferChecks(terrain,size,factor);
            for(int[] size:new int[][]{{17,15,9},{35,29,17},{72,70,64}})
                for(int rows:new int[]{0,1})solverChecks(terrain,size,rows);
            System.out.println("ALL REGULAR PLANE CHECKS PASSED (P, P^T, V-cycle and complete solver fields bitwise)");
        } finally {
            for(String key:keys)if(previous.getProperty(key)==null)System.clearProperty(key);else System.setProperty(key,previous.getProperty(key));
        }
    }

    private static SimulationConfig config(int[] size){
        SimulationConfig c=new SimulationConfig();c.nx=size[0];c.ny=size[1];c.nz=size[2];
        c.lengthX=22000;c.lengthY=22000;c.zMin=5;c.zMax=725;c.sliceAgl=15;c.windFromDegrees=135;
        c.pressureTolerance=1e-9;c.pressureMaxIterations=10000;return c;
    }
    private static LinearPressureMultigrid helper(MacSolver s,boolean planes,int factor){
        System.setProperty("wind.mg.regularPlanes",Boolean.toString(planes));
        return new LinearPressureMultigrid(s.nx,s.ny,s.nz,s.fluid,s.connectivity,s.inverseLineDiagonal,s.cx,s.cy,s.cz,factor);
    }
    private static Object field(Object owner,String name)throws Exception{
        Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(owner);
    }
    private static void restrict(Object transfer,double[] input)throws Exception{
        Method method=Arrays.stream(transfer.getClass().getDeclaredMethods()).filter(m->m.getName().equals("restrict")).findFirst().orElseThrow(AssertionError::new);
        Class<?> source=method.getParameterTypes()[0];
        Object callback=Proxy.newProxyInstance(source.getClassLoader(),new Class<?>[]{source},
                (proxy,m,args)->input[(Integer)args[0]]);
        method.setAccessible(true);method.invoke(transfer,callback);
    }
    private static void prolong(Object transfer,double[] output)throws Exception{
        Method method=transfer.getClass().getDeclaredMethod("prolong",double[].class);
        method.setAccessible(true);method.invoke(transfer,(Object)output);
    }
    private static void fill(double[] values,int count,int seed){
        Random random=new Random(seed);for(int i=0;i<count;i++)values[i]=i%19==0?-0.0:random.nextDouble()-.5;
    }
    private static void transferChecks(Terrain terrain,int[] size,int factor)throws Exception{
        System.setProperty("wind.mg","false");System.setProperty("wind.mg.lineTileRows","0");
        MacSolver s=new MacSolver(config(size),terrain);
        LinearPressureMultigrid ordinary=helper(s,false,factor),specialized=helper(s,true,factor);
        Object a=field(ordinary,"firstTransfer"),b=field(specialized,"firstTransfer");
        Object at=field(a,"target"),bt=field(b,"target");
        boolean[] sourcePlanes=(boolean[])field(b,"sourcePlanes"),targetPlanes=(boolean[])field(b,"targetPlanes");
        if(!some(sourcePlanes,true)||!some(sourcePlanes,false)||!some(targetPlanes,true))
            throw new AssertionError("Fixture does not exercise regular and irregular source planes");
        fill(s.rhs,s.n,5512);restrict(a,s.rhs);restrict(b,s.rhs);
        double[] ab=(double[])field(at,"b"),bb=(double[])field(bt,"b");same(ab,bb,ab.length,"P^T");
        double[] ax=(double[])field(at,"x"),bx=(double[])field(bt,"x");fill(ax,ax.length,9021);System.arraycopy(ax,0,bx,0,ax.length);
        fill(s.pressure,s.n,127);System.arraycopy(s.pressure,0,s.preconditioned,0,s.n);
        prolong(a,s.pressure);prolong(b,s.preconditioned);same(s.pressure,s.preconditioned,s.n,"P");
        ordinary.apply(s.rhs,s.preconditioned);System.arraycopy(s.preconditioned,0,s.pressure,0,s.n);
        Arrays.fill(s.preconditioned,Double.NaN);specialized.apply(s.rhs,s.preconditioned);same(s.pressure,s.preconditioned,s.n,"V-cycle");
        System.out.println("PASS regular_planes_transfer grid="+Arrays.toString(size)+" firstFactor="+factor+" P/P^T/V-cycle bitwise");
    }
    private static boolean some(boolean[] values,boolean expected){for(boolean value:values)if(value==expected)return true;return false;}
    private static MacSolver initialized(Terrain terrain,int[] size,boolean planes,int rows){
        System.setProperty("wind.mg","true");System.setProperty("wind.mg.regularPlanes",Boolean.toString(planes));
        System.setProperty("wind.mg.lineTileRows",Integer.toString(rows));
        MacSolver s=new MacSolver(config(size),terrain);Random random=new Random(68219);
        for(MacSolver.Face f:new MacSolver.Face[]{s.u,s.v,s.w})for(int id=0;id<f.values.length;id++)
            if(f.type[id]==1)f.values[id]+=.2*(random.nextDouble()-.5);
        s.initialize();return s;
    }
    private static void solverChecks(Terrain terrain,int[] size,int rows){
        MacSolver a=initialized(terrain,size,false,0),b=initialized(terrain,size,true,rows);
        for(int step=0;step<=3;step++){
            if(step>0){a.advance(.05);b.advance(.05);}
            same(a.pressure,b.pressure,a.n,"pressure");same(a.rhs,b.rhs,a.n,"rhs");
            same(a.u.values,b.u.values,a.u.values.length,"u");same(a.v.values,b.v.values,a.v.values.length,"v");same(a.w.values,b.w.values,a.w.values.length,"w");
            if(a.lastPressureIterations!=b.lastPressureIterations||Double.doubleToRawLongBits(a.lastPressureResidual)!=Double.doubleToRawLongBits(b.lastPressureResidual))
                throw new AssertionError("Pressure convergence differs");
        }
        System.out.println("PASS regular_planes_solver grid="+Arrays.toString(size)+" tileRows="+rows+" init+3steps fields/CG bitwise");
    }
    private static void same(double[] a,double[] b,int count,String label){
        for(int i=0;i<count;i++)if(!Double.isFinite(a[i])||!Double.isFinite(b[i])
                ||Double.doubleToRawLongBits(a[i])!=Double.doubleToRawLongBits(b[i]))
            throw new AssertionError(label+" differs at "+i+": "+Double.toHexString(a[i])+" vs "+Double.toHexString(b[i]));
    }
}
