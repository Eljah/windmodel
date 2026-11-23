package solver.verified;

import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/** Numerical validation and genuine pressure-only timing; never a flow result. */
public final class LinearPressureMultigridChecks {
    private LinearPressureMultigridChecks(){}
    public static void main(String[] args)throws Exception {
        Locale.setDefault(Locale.ROOT);int benchmark=0,factor=4;boolean baseline=true,memoryOnly=false;
        for(String arg:args){
            if(arg.startsWith("--benchmark="))benchmark=Integer.parseInt(arg.substring(12));
            else if(arg.startsWith("--factor="))factor=Integer.parseInt(arg.substring(9));
            else if(arg.equals("--no-baseline"))baseline=false;
            else if(arg.equals("--memory"))memoryOnly=true;
            else throw new IllegalArgumentException("Unknown argument: "+arg);
        }
        if(memoryOnly){
            System.out.printf("fine1056x1056x72 linear_factor2_bound_bytes=%d linear_factor4_bound_bytes=%d constant_factor4_bound_bytes=%d%n",
                    LinearPressureMultigrid.estimateOwnedBytes(1056,1056,72,2),
                    LinearPressureMultigrid.estimateOwnedBytes(1056,1056,72,4),
                    PressureMultigrid.estimateOwnedBytes(1056,1056,72,4));return;
        }
        Terrain terrain=Terrain.load(Paths.get("data/uslon-expanded/verkhny_uslon_expanded_dem_133.csv"));
        if(benchmark>0){benchmark(terrain,benchmark,factor,baseline);return;}
        for(int from:new int[]{135,270}){
            MacSolver s=new MacSolver(config(69,57,27,from),terrain);
            LinearPressureMultigrid mg=make(s,factor);
            int n=s.n;double[] a=new double[n],b=new double[n],ma=new double[n],mb=new double[n],sum=new double[n],msum=new double[n];
            Random random=new Random(15817+from);
            for(int id:s.active){a[id]=random.nextDouble()-.5;b[id]=random.nextDouble()-.5;sum[id]=a[id]+.73*b[id];}
            mg.multiply(a,ma);s.applyPressureOperator(a,mb);
            double operatorError=0;for(int id:s.active)operatorError=Math.max(operatorError,Math.abs(ma[id]-mb[id]));
            require(operatorError==0,"Fine operator differs from MacSolver: "+operatorError);
            mg.apply(a,ma);mg.apply(b,mb);mg.apply(sum,msum);
            double aMb=dot(s,a,mb),bMa=dot(s,b,ma),aMa=dot(s,a,ma),lin2=0,scale2=0;
            for(int id:s.active){double expected=ma[id]+.73*mb[id],d=msum[id]-expected;lin2+=d*d;scale2+=expected*expected;}
            double symmetry=Math.abs(aMb-bMa)/Math.sqrt(dot(s,a,ma)*dot(s,b,mb));
            double linearity=Math.sqrt(lin2/scale2);
            require(symmetry<2e-12,"V-cycle is not symmetric: "+symmetry);
            require(aMa>0,"V-cycle is not positive definite on test vector");
            require(linearity<2e-12,"V-cycle is not linear: "+linearity);
            System.out.printf("PASS from=%d odd_grid=%dx%dx%d operator_error=%.3g symmetry=%.3g linearity=%.3g rBr=%.9g levels=%d memory_bytes=%d%n",
                    from,s.nx,s.ny,s.nz,operatorError,symmetry,linearity,aMa,mg.levelCount(),mg.ownedBytes());
            // A manufactured discrete pressure field tests an actual solve,
            // including the low horizontal modes missed by independent lines.
            for(int id:s.active){int i=id%s.nx,j=id/s.nx%s.ny,k=id/s.nxy;
                a[id]=Math.cos(.6*Math.PI*(i+.5)/s.nx)*Math.sin(.4*Math.PI*(j+.5)/s.ny)+.1*Math.cos(Math.PI*(k+.5)/s.nz);}
            mg.multiply(a,b);Result result=solve(s,mg,b,true);
            double err=0,exact2=0;for(int id:s.active){double d=result.solution[id]-a[id];err+=d*d;exact2+=a[id]*a[id];}
            double pressureError=Math.sqrt(err/exact2);
            require(pressureError<1e-5,"Manufactured pressure error too large: "+pressureError);
            System.out.printf("PASS manufactured_solve iterations=%d true_residual=%.9g pressure_error=%.9g seconds=%.6f%n",
                    result.iterations,result.residual,pressureError,result.seconds);
        }
        System.out.println("ALL MULTIGRID CHECKS PASSED");
    }

    private static SimulationConfig config(int nx,int ny,int nz,int from){
        SimulationConfig c=new SimulationConfig();c.nx=nx;c.ny=ny;c.nz=nz;
        c.lengthX=22000;c.lengthY=22000;c.zMin=5;c.zMax=725;c.sliceAgl=15;
        c.windFromDegrees=from;c.pressureTolerance=1e-7;c.pressureMaxIterations=10000;
        return c;
    }
    private static LinearPressureMultigrid make(MacSolver s,int factor){
        byte[] bits=new byte[s.n];
        for(int id:s.active){int i=id%s.nx,j=id/s.nx%s.ny,k=id/s.nxy,b=0;
            if(s.isFluid(i-1,j,k))b|=1;if(s.isFluid(i+1,j,k))b|=2;
            if(s.isFluid(i,j-1,k))b|=4;if(s.isFluid(i,j+1,k))b|=8;
            if(s.isFluid(i,j,k-1))b|=16;if(s.isFluid(i,j,k+1))b|=32;
            if((i==0&&s.uIn<0)||(i==s.nx-1&&s.uIn>0))b|=64;
            if((j==0&&s.vIn<0)||(j==s.ny-1&&s.vIn>0))b|=128;
            bits[id]=(byte)b;
        }
        return new LinearPressureMultigrid(s.nx,s.ny,s.nz,s.fluid,bits,s.inverseLineDiagonal,s.cx,s.cy,s.cz,factor);
    }
    private static void benchmark(Terrain terrain,int grid,int factor,boolean baseline){
        long begin=System.nanoTime();MacSolver s=new MacSolver(config(grid,grid,72,135),terrain);
        LinearPressureMultigrid mg=make(s,factor);
        System.out.printf("SETUP grid=%dx%dx%d active=%d threads=%d factor=%d levels=%d coarse_memory_bytes=%d seconds=%.6f%n",
                s.nx,s.ny,s.nz,s.active.length,GridThreads.THREADS,factor,mg.levelCount(),mg.ownedBytes(),(System.nanoTime()-begin)*1e-9);
        double[] b=new double[s.n];s.applyBoundaries();
        for(int id:s.active){int i=id%s.nx,j=id/s.nx%s.ny,k=id/s.nxy;b[id]=-s.divergence(i,j,k);}
        if(baseline){Result result=solve(s,mg,b,false);
            System.out.printf("BASELINE initial_projection iterations=%d true_residual=%.9g seconds=%.6f%n",result.iterations,result.residual,result.seconds);}
        Result result=solve(s,mg,b,true);
        System.out.printf("MULTIGRID initial_projection iterations=%d true_residual=%.9g seconds=%.6f%n",result.iterations,result.residual,result.seconds);
        System.out.println("PRESSURE-ONLY BENCHMARK: no physical flow time was advanced; this is not an atlas result.");
    }
    private static Result solve(MacSolver s,LinearPressureMultigrid mg,double[] b,boolean useMg){
        double[] x=new double[s.n],r=b.clone(),p=new double[s.n],z=new double[s.n],ap=new double[s.n];
        double b2=dot(s,b,b),target=s.config.pressureTolerance*s.config.pressureTolerance*b2;
        long start=System.nanoTime();
        if(useMg)mg.apply(r,z);else line(s,r,z);
        System.arraycopy(z,0,p,0,s.n);double rz=dot(s,r,z);int iteration=0;
        for(;iteration<s.config.pressureMaxIterations;){
            mg.multiply(p,ap);double pAp=dot(s,p,ap);require(pAp>0&&Double.isFinite(pAp),"PCG lost positive definiteness");
            double alpha=rz/pAp,r2=0;
            for(int id:s.active){x[id]+=alpha*p[id];r[id]-=alpha*ap[id];r2+=r[id]*r[id];}
            iteration++;if(r2<=target)break;
            if(useMg)mg.apply(r,z);else line(s,r,z);
            double next=dot(s,r,z),beta=next/rz;
            for(int id:s.active)p[id]=z[id]+beta*p[id];rz=next;
        }
        mg.multiply(x,ap);double r2=0;
        for(int id:s.active){double q=b[id]-ap[id];r2+=q*q;}
        double residual=Math.sqrt(r2/b2);require(residual<=s.config.pressureTolerance*1.05,"PCG did not meet true residual: "+residual);
        return new Result(x,iteration,residual,(System.nanoTime()-start)*1e-9);
    }
    private static void line(MacSolver s,double[] r,double[] z){
        for(int id:s.active)z[id]=(r[id]+(id>=s.nxy&&s.fluid[id-s.nxy]?s.cz*z[id-s.nxy]:0))*s.inverseLineDiagonal[id];
        for(int a=s.active.length-1;a>=0;a--){int id=s.active[a];if(id+s.nxy<s.n&&s.fluid[id+s.nxy])z[id]+=s.cz*s.inverseLineDiagonal[id]*z[id+s.nxy];}
    }
    private static double dot(MacSolver s,double[] a,double[] b){double sum=0;for(int id:s.active)sum+=a[id]*b[id];return sum;}
    private static void require(boolean test,String message){if(!test)throw new AssertionError(message);}
    private static final class Result{
        final double[] solution;final int iterations;final double residual,seconds;
        Result(double[] solution,int iterations,double residual,double seconds){this.solution=solution;this.iterations=iterations;this.residual=residual;this.seconds=seconds;}
    }
}
