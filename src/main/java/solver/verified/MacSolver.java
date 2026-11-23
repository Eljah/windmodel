package solver.verified;

import java.util.Arrays;

/** Deterministic first-order finite-difference MAC projection in physical SI units.
 * Staircase terrain, upwind transport, complete explicit Laplacian, free-slip lid.
 * This is an idealized neutral constant-viscosity flow, not a meteorological forecast.
 */
public final class MacSolver {
    public final SimulationConfig config;
    public final Terrain terrain;
    public final int nx,ny,nz,nxy,n;
    public final double dx,dy,dz,uIn,vIn;
    public final double[] ground, pressure;
    public final boolean[] fluid;
    public final Face u,v,w;
    public final int[] active;
    public final boolean compactMemory;
    private final boolean parallelGrid;
    // Opt-in until a full-grid comparison has completed. This changes only
    // traversal and buffer writes; arithmetic and pressure tolerances are shared.
    private final boolean fastScans;
    private final PressurePreconditioner multigrid;
    private boolean exportOnly;
    // Six neighbour bits plus the x/y pressure-outlet flags. Indices follow the regular grid.
    final byte[] connectivity;
    final double[] diagonalByMask,inverseLineDiagonal,rhs;
    double[] residual,direction,preconditioned,product;
    final double cx,cy,cz;
    public double time=0, lastPressureResidual=0, lastChange=0, lastDt=0,lastCfl=0;
    public int step=0,lastPressureIterations=0;

    public MacSolver(SimulationConfig config,Terrain terrain){
        config.validate();
        compactMemory=GridResources.compactMemoryRequested();
        GridResources.requireHeap(config,Runtime.getRuntime().maxMemory(),compactMemory);
        if(compactMemory)lastChange=Double.NaN;
        this.config=config;this.terrain=terrain;
        nx=config.nx;ny=config.ny;nz=config.nz;nxy=nx*ny;n=nxy*nz;
        parallelGrid=n>=262144&&GridThreads.THREADS>1;
        fastScans=Boolean.getBoolean("wind.fastScans");
        dx=config.lengthX/nx;dy=config.lengthY/ny;dz=(config.zMax-config.zMin)/nz;
        cx=1/(dx*dx);cy=1/(dy*dy);cz=1/(dz*dz);uIn=config.east();vIn=config.north();
        ground=new double[nxy];fluid=new boolean[n];int count=0;
        for(int j=0;j<ny;j++)for(int i=0;i<nx;i++){
            double h=terrain.elevation(x(i),y(j));ground[j*nx+i]=h;
            if(h+Math.max(3*dz,config.sliceAgl+dz)>=config.zMax)throw new IllegalArgumentException("Insufficient air above terrain / requested slice");
            for(int k=0;k<nz;k++)if(z(k)>h){fluid[cell(i,j,k)]=true;count++;}
        }
        if(count==0)throw new IllegalArgumentException("No fluid cells");
        active=new int[count];int a=0;for(int id=0;id<n;id++)if(fluid[id])active[a++]=id;
        pressure=new double[n];rhs=new double[n];
        if(!compactMemory){residual=new double[n];direction=new double[n];preconditioned=new double[n];product=preconditioned;}
        connectivity=new byte[n];diagonalByMask=new double[256];inverseLineDiagonal=new double[n];
        // Preserve the original addition order exactly; at most 256 stencils exist.
        for(int mask=0;mask<256;mask++){
            double diagonal=0;
            if((mask&1)!=0)diagonal+=cx;if((mask&2)!=0)diagonal+=cx;
            if((mask&4)!=0)diagonal+=cy;if((mask&8)!=0)diagonal+=cy;
            if((mask&16)!=0)diagonal+=cz;if((mask&32)!=0)diagonal+=cz;
            if((mask&64)!=0)diagonal+=2*cx;if((mask&128)!=0)diagonal+=2*cy;
            diagonalByMask[mask]=diagonal;
        }
        for(int id:active){int k=id/nxy,j=(id%nxy)/nx,i=id%nx;
            int mask=0;
            if(isFluid(i-1,j,k))mask|=1;
            if(isFluid(i+1,j,k))mask|=2;
            if(isFluid(i,j-1,k))mask|=4;
            if(isFluid(i,j+1,k))mask|=8;
            if(isFluid(i,j,k-1))mask|=16;
            if(isFluid(i,j,k+1))mask|=32;
            // Zero pressure at outlet faces, half a cell away from pressure centre.
            if((i==0&&uIn<0)||(i==nx-1&&uIn>0))mask|=64;
            if((j==0&&vIn<0)||(j==ny-1&&vIn>0))mask|=128;
            connectivity[id]=(byte)mask;
            inverseLineDiagonal[id]=1/(diagonalByMask[mask]-((mask&16)!=0?cz*cz*inverseLineDiagonal[id-nxy]:0));
        }
        u=new Face(0,nx+1,ny,nz);v=new Face(1,nx,ny+1,nz);w=new Face(2,nx,ny,nz+1);
        for(Face f:new Face[]{u,v,w})for(int k=0;k<f.sz;k++)for(int j=0;j<f.sy;j++)for(int i=0;i<f.sx;i++){
            int id=f.index(i,j,k);int leftI=i-(f.component==0?1:0),leftJ=j-(f.component==1?1:0),leftK=k-(f.component==2?1:0);
            boolean left=isFluid(leftI,leftJ,leftK),right=isFluid(i,j,k);
            if(left&&right)f.type[id]=1;
            else if(f.component==0&&(i==0||i==nx)&&(left||right)&&uIn!=0){f.type[id]=(byte)(((i==0&&uIn>0)||(i==nx&&uIn<0))?2:3);}
            else if(f.component==1&&(j==0||j==ny)&&(left||right)&&vIn!=0){f.type[id]=(byte)(((j==0&&vIn>0)||(j==ny&&vIn<0))?2:3);}
            if(f.type[id]!=0)f.values[id]=f.component==0?uIn:f.component==1?vIn:0;
        }
        bindPressureScratch();
        multigrid=!Boolean.getBoolean("wind.mg")?null:GridResources.linearMultigridRequested()
                ?new LinearPressureMultigrid(nx,ny,nz,fluid,connectivity,inverseLineDiagonal,cx,cy,cz)
                :new PressureMultigrid(nx,ny,nz,fluid,connectivity,inverseLineDiagonal,cx,cy,cz);
    }
    public String pressurePreconditioner(){return multigrid==null?"vertical-line block Jacobi":multigrid instanceof LinearPressureMultigrid?"symmetric trilinear multigrid":"symmetric geometric aggregation multigrid";}
    /** Final export only needs live velocities and pressure. Release the three
     * former velocity buffers (also PCG scratch in compact mode) before CSV formatting. */
    public void releaseTransientBuffersForExport(){
        exportOnly=true;
        u.buffer=null;v.buffer=null;w.buffer=null;
        residual=null;direction=null;preconditioned=null;product=null;
    }
    private void levels(int count,GridThreads.RangeTask task){
        if(parallelGrid)GridThreads.ranges(count,1,task);else task.run(0,count);
    }
    public int cell(int i,int j,int k){return (k*ny+j)*nx+i;}
    public double x(int i){return (i+0.5)*dx-config.lengthX/2;}
    public double y(int j){return (j+0.5)*dy-config.lengthY/2;}
    public double z(int k){return config.zMin+(k+0.5)*dz;}
    public boolean isFluid(int i,int j,int k){return i>=0&&i<nx&&j>=0&&j<ny&&k>=0&&k<nz&&fluid[cell(i,j,k)];}
    public void initialize(){applyBoundaries();project(1);Arrays.fill(pressure,0);}

    public final class Face {
        public final int component,sx,sy,sz;
        public final byte[] type; // 0 blocked; 1 evolved; 2 fixed inflow; 3 pressure outlet
        public double[] values,buffer;
        Face(int component,int sx,int sy,int sz){this.component=component;this.sx=sx;this.sy=sy;this.sz=sz;type=new byte[sx*sy*sz];values=new double[type.length];buffer=new double[type.length];}
        public int index(int i,int j,int k){return(k*sy+j)*sx+i;}
        double get(int i,int j,int k){
            if((i<0&&uIn>0)||(i>=sx&&uIn<0)||(j<0&&vIn>0)||(j>=sy&&vIn<0))return component==0?uIn:component==1?vIn:0;
            double sign=k<0&&!config.freeSlipBottom?-1:1;
            i=Math.max(0,Math.min(sx-1,i));j=Math.max(0,Math.min(sy-1,j));k=Math.max(0,Math.min(sz-1,k));
            return sign*values[index(i,j,k)];
        }
        void swap(){double[] old=values;values=buffer;buffer=old;}
    }
    public void applyBoundaries(){
        for(Face f:new Face[]{u,v,w})levels(f.sz,(first,last)->{for(int k=first;k<last;k++)for(int j=0;j<f.sy;j++)for(int i=0;i<f.sx;i++){
            int id=f.index(i,j,k);
            if(f.type[id]==0)f.values[id]=0;
            else if(f.type[id]==2)f.values[id]=f.component==0?uIn:vIn;
            else if(f.type[id]==3){
                int ii=i,jj=j;
                if(f.component==0)ii=i==0?1:f.sx-2;
                if(f.component==1)jj=j==0?1:f.sy-2;
                f.values[id]=f.values[f.index(ii,jj,k)];
            }
        }});
    }
    public double stableDt(){
        double[] max;
        if(fastScans)max=velocityMaxima(true);
        else{
            max=new double[3];
            for(Face f:new Face[]{u,v,w})for(double value:f.values){if(!Double.isFinite(value))throw new ArithmeticException("Non-finite velocity");max[f.component]=Math.max(max[f.component],Math.abs(value));}
        }
        return Math.min(config.dtMax,config.cfl/(max[0]/dx+max[1]/dy+max[2]/dz+2*config.viscosity*(cx+cy+cz)));
    }
    /** Max of nonnegative absolute values is independent of partition order.
     * Every face is scanned, including blocked ones, as in the original path. */
    private double[] velocityMaxima(boolean requireFinite){
        int parts=parallelGrid?64:1;double[] partial=new double[3*parts];
        GridThreads.ranges(parts,1,(first,last)->{for(int part=first;part<last;part++){
            for(int component=0;component<3;component++){
                double[] values=component==0?u.values:component==1?v.values:w.values;
                int from=(int)((long)values.length*part/parts),to=(int)((long)values.length*(part+1)/parts);
                double max=0;
                for(int id=from;id<to;id++){
                    double value=values[id];
                    if(requireFinite&&!Double.isFinite(value))throw new ArithmeticException("Non-finite velocity");
                    max=Math.max(max,Math.abs(value));
                }
                partial[component*parts+part]=max;
            }
        }});
        double[] result=new double[3];
        for(int component=0;component<3;component++)for(int part=0;part<parts;part++)
            result[component]=Math.max(result[component],partial[component*parts+part]);
        return result;
    }
    public void advance(double dt){
        if(exportOnly)throw new IllegalStateException("Solver working buffers were released for final export");
        if(!(dt>0)||!Double.isFinite(dt))throw new IllegalArgumentException("Invalid time step");
        applyBoundaries();
        double maxU=0,maxV=0,maxW=0;
        if(fastScans){double[] max=velocityMaxima(false);maxU=max[0];maxV=max[1];maxW=max[2];}
        else{for(double q:u.values)maxU=Math.max(maxU,Math.abs(q));for(double q:v.values)maxV=Math.max(maxV,Math.abs(q));for(double q:w.values)maxW=Math.max(maxW,Math.abs(q));}
        lastCfl=dt*(maxU/dx+maxV/dy+maxW/dz+2*config.viscosity*(cx+cy+cz));
        if(lastCfl>0.80000001)throw new ArithmeticException("Unstable requested step, combined CFL="+lastCfl);
        transport(u,dt);transport(v,dt);transport(w,dt);
        u.swap();v.swap();w.swap();applyBoundaries();project(dt);
        double d=0,norm=0;
        if(fastScans&&compactMemory){
            for(Face f:new Face[]{u,v,w})GridThreads.ranges(f.values.length,262144,(first,last)->{
                for(int id=first;id<last;id++)if(f.type[id]!=0&&!Double.isFinite(f.values[id]))
                    throw new ArithmeticException("Non-finite velocity after projection");
            });
        }else{
            // Preserve the sequential summation order of noncompact lastChange.
            for(Face f:new Face[]{u,v,w})for(int id=0;id<f.values.length;id++)if(f.type[id]!=0){double q=f.values[id];if(!Double.isFinite(q))throw new ArithmeticException("Non-finite velocity after projection");if(!compactMemory){double delta=q-f.buffer[id];d+=delta*delta;norm+=q*q;}}
        }
        lastChange=compactMemory?Double.NaN:Math.sqrt(d/Math.max(norm,1e-30));lastDt=dt;time+=dt;step++;
    }
    private void transport(Face f,double dt){
        if(!fastScans)System.arraycopy(f.values,0,f.buffer,0,f.values.length);
        levels(f.sz,(first,last)->{for(int k=first;k<last;k++)for(int j=0;j<f.sy;j++)for(int i=0;i<f.sx;i++){
            int id=f.index(i,j,k);
            if(f.type[id]!=1){if(fastScans)f.buffer[id]=f.values[id];continue;}
            double q=f.values[id],ux,vy,wz,west,east,south,north,down,up;
            if(i>0&&i<f.sx-1&&j>0&&j<f.sy-1&&k>0&&k<f.sz-1){
                int ui=u.index(i,j,k),vi=v.index(i,j,k),wi=w.index(i,j,k);
                int upPlane=u.sx*u.sy,vpPlane=v.sx*v.sy,wpPlane=w.sx*w.sy;
                if(f.component==0){
                    ux=q;vy=.25*(v.values[vi-1]+v.values[vi]+v.values[vi+v.sx-1]+v.values[vi+v.sx]);
                    wz=.25*(w.values[wi-1]+w.values[wi]+w.values[wi+wpPlane-1]+w.values[wi+wpPlane]);
                }else if(f.component==1){
                    vy=q;ux=.25*(u.values[ui-u.sx]+u.values[ui-u.sx+1]+u.values[ui]+u.values[ui+1]);
                    wz=.25*(w.values[wi-w.sx]+w.values[wi]+w.values[wi+wpPlane-w.sx]+w.values[wi+wpPlane]);
                }else{
                    wz=q;ux=.25*(u.values[ui-upPlane]+u.values[ui-upPlane+1]+u.values[ui]+u.values[ui+1]);
                    vy=.25*(v.values[vi-vpPlane]+v.values[vi-vpPlane+v.sx]+v.values[vi]+v.values[vi+v.sx]);
                }
                int plane=f.sx*f.sy;
                west=f.values[id-1];east=f.values[id+1];south=f.values[id-f.sx];north=f.values[id+f.sx];down=f.values[id-plane];up=f.values[id+plane];
            }else{
                if(f.component==0){ux=q;vy=.25*(v.get(i-1,j,k)+v.get(i,j,k)+v.get(i-1,j+1,k)+v.get(i,j+1,k));wz=.25*(w.get(i-1,j,k)+w.get(i,j,k)+w.get(i-1,j,k+1)+w.get(i,j,k+1));}
                else if(f.component==1){vy=q;ux=.25*(u.get(i,j-1,k)+u.get(i+1,j-1,k)+u.get(i,j,k)+u.get(i+1,j,k));wz=.25*(w.get(i,j-1,k)+w.get(i,j,k)+w.get(i,j-1,k+1)+w.get(i,j,k+1));}
                else{wz=q;ux=.25*(u.get(i,j,k-1)+u.get(i+1,j,k-1)+u.get(i,j,k)+u.get(i+1,j,k));vy=.25*(v.get(i,j,k-1)+v.get(i,j+1,k-1)+v.get(i,j,k)+v.get(i,j+1,k));}
                west=f.get(i-1,j,k);east=f.get(i+1,j,k);south=f.get(i,j-1,k);north=f.get(i,j+1,k);down=f.get(i,j,k-1);up=f.get(i,j,k+1);
            }
            double advection=ux*(ux>=0?(q-west)/dx:(east-q)/dx)+vy*(vy>=0?(q-south)/dy:(north-q)/dy)+wz*(wz>=0?(q-down)/dz:(up-q)/dz);
            double laplacian=(east-2*q+west)*cx+(north-2*q+south)*cy+(up-2*q+down)*cz;
            f.buffer[id]=q+dt*(-advection+config.viscosity*laplacian);
        }});
    }
    public double divergence(int i,int j,int k){return(u.values[u.index(i+1,j,k)]-u.values[u.index(i,j,k)])/dx+(v.values[v.index(i,j+1,k)]-v.values[v.index(i,j,k)])/dy+(w.values[w.index(i,j,k+1)]-w.values[w.index(i,j,k)])/dz;}
    public void project(double dt){
        if(fastScans){
            // rhs is a separate, zero-initialized array, never a pressure or
            // velocity scratch alias. Only fluid entries are ever assigned;
            // therefore blocked entries remain +0.0 throughout this solver.
            levels(nz,(first,last)->{for(int k=first;k<last;k++)for(int j=0;j<ny;j++){
                int base=(k*ny+j)*nx;
                for(int i=0;i<nx;i++){int id=base+i;if(fluid[id])rhs[id]=-divergence(i,j,k)/dt;}
            }});
        }else{
            Arrays.fill(rhs,0);
            for(int id:active){int k=id/nxy,j=(id%nxy)/nx,i=id%nx;rhs[id]=-divergence(i,j,k)/dt;}
        }
        solvePressure(rhs,pressure);
        for(Face f:new Face[]{u,v,w})levels(f.sz,(first,last)->{for(int k=first;k<last;k++)for(int j=0;j<f.sy;j++)for(int i=0;i<f.sx;i++){
            int id=f.index(i,j,k);double gradient=0;
            if(f.type[id]==1){
                if(f.component==0)gradient=(pressure[cell(i,j,k)]-pressure[cell(i-1,j,k)])/dx;
                if(f.component==1)gradient=(pressure[cell(i,j,k)]-pressure[cell(i,j-1,k)])/dy;
                if(f.component==2)gradient=(pressure[cell(i,j,k)]-pressure[cell(i,j,k-1)])/dz;
            }else if(f.type[id]==3){
                if(f.component==0)gradient=i==0?2*pressure[cell(0,j,k)]/dx:-2*pressure[cell(nx-1,j,k)]/dx;
                if(f.component==1)gradient=j==0?2*pressure[cell(i,0,k)]/dy:-2*pressure[cell(i,ny-1,k)]/dy;
            }
            f.values[id]-=dt*gradient;
        }});
        // Do not reapply outlet extrapolation here: it would destroy D u = 0.
    }
    public void applyPressureOperator(double[] input,double[] output){
        if(multigrid!=null){multigrid.multiply(input,output);return;}
        GridThreads.ranges(active.length,262144,(first,last)->{for(int a=first;a<last;a++){int id=active[a];int mask=connectivity[id]&255;double value=diagonalByMask[mask]*input[id];
            if((mask&1)!=0)value-=cx*input[id-1];if((mask&2)!=0)value-=cx*input[id+1];
            if((mask&4)!=0)value-=cy*input[id-nx];if((mask&8)!=0)value-=cy*input[id+nx];
            if((mask&16)!=0)value-=cz*input[id-nxy];if((mask&32)!=0)value-=cz*input[id+nxy];
            output[id]=value;
        }});
    }
    double pressureDiagonal(int id){return diagonalByMask[connectivity[id]&255];}
    private void precondition(double[] input,double[] output){
        if(multigrid!=null){multigrid.apply(input,output);return;}
        for(int id:active)output[id]=(input[id]+((connectivity[id]&16)!=0?cz*output[id-nxy]:0))*inverseLineDiagonal[id];
        for(int a=active.length-1;a>=0;a--){int id=active[a];if((connectivity[id]&32)!=0)output[id]+=cz*inverseLineDiagonal[id]*output[id+nxy];}
    }
    /** Transport overwrites these entire buffers before their next use as velocities. */
    private void bindPressureScratch(){
        if(compactMemory){
            residual=u.buffer;direction=v.buffer;preconditioned=w.buffer;product=preconditioned;
        }
    }
    // Fixed partitions make reductions reproducible across worker counts.
    // Accumulation order differs from the old single long sum by roundoff only.
    private int reductionParts(){return active.length>=262144?64:1;}
    private int partStart(int part,int parts){return(int)((long)active.length*part/parts);}
    private static double total(double[] parts){double s=0;for(double p:parts)s+=p;return s;}
    private double dot(double[] x,double[] y){
        int parts=reductionParts();double[] sums=new double[parts];
        GridThreads.ranges(parts,1,(first,last)->{for(int part=first;part<last;part++){
            double sum=0;for(int a=partStart(part,parts),end=partStart(part+1,parts);a<end;a++){int id=active[a];sum+=x[id]*y[id];}
            sums[part]=sum;
        }});return total(sums);
    }
    private double setResidual(double[] b,double[] ax,double[] r){
        int parts=reductionParts();double[] sums=new double[parts];
        GridThreads.ranges(parts,1,(first,last)->{for(int part=first;part<last;part++){
            double sum=0;for(int a=partStart(part,parts),end=partStart(part+1,parts);a<end;a++){int id=active[a];double q=b[id]-ax[id];r[id]=q;sum+=q*q;}
            sums[part]=sum;
        }});return total(sums);
    }
    private double startDirection(double[] r,double[] z,double[] p){
        int parts=reductionParts();double[] sums=new double[parts];
        GridThreads.ranges(parts,1,(first,last)->{for(int part=first;part<last;part++){
            double sum=0;for(int a=partStart(part,parts),end=partStart(part+1,parts);a<end;a++){int id=active[a];p[id]=z[id];sum+=r[id]*z[id];}
            sums[part]=sum;
        }});return total(sums);
    }
    private double applyAndDot(double[] input,double[] output){
        int parts=reductionParts();double[] sums=new double[parts];
        GridThreads.ranges(parts,1,(first,last)->{for(int part=first;part<last;part++){
            double sum=0;for(int a=partStart(part,parts),end=partStart(part+1,parts);a<end;a++){
                int id=active[a],mask=connectivity[id]&255;double value=diagonalByMask[mask]*input[id];
                if((mask&1)!=0)value-=cx*input[id-1];if((mask&2)!=0)value-=cx*input[id+1];
                if((mask&4)!=0)value-=cy*input[id-nx];if((mask&8)!=0)value-=cy*input[id+nx];
                if((mask&16)!=0)value-=cz*input[id-nxy];if((mask&32)!=0)value-=cz*input[id+nxy];
                output[id]=value;sum+=input[id]*value;
            }sums[part]=sum;
        }});return total(sums);
    }
    private double updateSolutionResidual(double[] solution,double[] r,double[] p,double[] ap,double alpha){
        int parts=reductionParts();double[] sums=new double[parts];
        GridThreads.ranges(parts,1,(first,last)->{for(int part=first;part<last;part++){
            double sum=0;for(int a=partStart(part,parts),end=partStart(part+1,parts);a<end;a++){
                int id=active[a];solution[id]+=alpha*p[id];r[id]-=alpha*ap[id];sum+=r[id]*r[id];
            }sums[part]=sum;
        }});return total(sums);
    }
    /** PCG with a vertical-line block-Jacobi preconditioner. Fails instead of hiding non-convergence. */
    public void solvePressure(double[] b,double[] solution){
        if(exportOnly)throw new IllegalStateException("Solver working buffers were released for final export");
        // advance() swaps velocity storage, so the scratch aliases must follow the new buffers.
        bindPressureScratch();
        double b2=dot(b,b);
        if(b2<1e-40){Arrays.fill(solution,0);lastPressureIterations=0;lastPressureResidual=0;return;}
        applyPressureOperator(solution,product);double r2=setResidual(b,product,residual);
        double target=config.pressureTolerance*config.pressureTolerance*b2;
        lastPressureIterations=0;
        if(r2>target){
            precondition(residual,preconditioned);double rz=startDirection(residual,preconditioned,direction);
            for(int iteration=1;iteration<=config.pressureMaxIterations;iteration++){
                double dAd=applyAndDot(direction,product);
                if(!(dAd>0)||!Double.isFinite(dAd))throw new ArithmeticException("Pressure operator lost positive definiteness");
                double alpha=rz/dAd;r2=updateSolutionResidual(solution,residual,direction,product,alpha);
                lastPressureIterations=iteration;if(r2<=target)break;
                precondition(residual,preconditioned);double nextRz=dot(residual,preconditioned);
                double beta=nextRz/rz;
                GridThreads.ranges(active.length,262144,(first,last)->{for(int a=first;a<last;a++){int id=active[a];direction[id]=preconditioned[id]+beta*direction[id];}});
                rz=nextRz;
            }
        }
        // Recompute true residual rather than relying only on recursive CG residual.
        applyPressureOperator(solution,product);r2=setResidual(b,product,residual);
        lastPressureResidual=Math.sqrt(r2/b2);
        if(!Double.isFinite(lastPressureResidual)||lastPressureResidual>config.pressureTolerance*1.05)throw new ArithmeticException("Pressure solve did not converge: residual="+lastPressureResidual+", iterations="+lastPressureIterations);
    }
    public double centerU(int i,int j,int k){return.5*(u.values[u.index(i,j,k)]+u.values[u.index(i+1,j,k)]);}
    public double centerV(int i,int j,int k){return.5*(v.values[v.index(i,j,k)]+v.values[v.index(i,j+1,k)]);}
    public double centerW(int i,int j,int k){return.5*(w.values[w.index(i,j,k)]+w.values[w.index(i,j,k+1)]);}
    /** rms divergence, max divergence, max centre speed, kinetic energy, relative net boundary flux. */
    public double[] diagnostics(){
        double d2=0,dmax=0,maxSpeed=0,energy=0,net=0,absoluteFlux=0;
        for(int id:active){int k=id/nxy,j=(id%nxy)/nx,i=id%nx;double d=divergence(i,j,k);d2+=d*d;dmax=Math.max(dmax,Math.abs(d));double a=centerU(i,j,k),b=centerV(i,j,k),c=centerW(i,j,k),s2=a*a+b*b+c*c;maxSpeed=Math.max(maxSpeed,Math.sqrt(s2));energy+=s2;}
        for(int k=0;k<nz;k++)for(int j=0;j<ny;j++){double a=-u.values[u.index(0,j,k)]*dy*dz,b=u.values[u.index(nx,j,k)]*dy*dz;net+=a+b;absoluteFlux+=Math.abs(a)+Math.abs(b);}
        for(int k=0;k<nz;k++)for(int i=0;i<nx;i++){double a=-v.values[v.index(i,0,k)]*dx*dz,b=v.values[v.index(i,ny,k)]*dx*dz;net+=a+b;absoluteFlux+=Math.abs(a)+Math.abs(b);}
        return new double[]{Math.sqrt(d2/active.length),dmax,maxSpeed,.5*config.density*dx*dy*dz*energy,Math.abs(net)/Math.max(absoluteFlux*.5,1e-30)};
    }
}

