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
    final int[] xm,xp,ym,yp,zm,zp;
    final double[] diagonal,inverseLineDiagonal,rhs,residual,direction,preconditioned,product;
    final double cx,cy,cz;
    public double time=0, lastPressureResidual=0, lastChange=0, lastDt=0,lastCfl=0;
    public int step=0,lastPressureIterations=0;

    public MacSolver(SimulationConfig config,Terrain terrain){
        config.validate();
        GridResources.requireHeap(config);
        this.config=config;this.terrain=terrain;
        nx=config.nx;ny=config.ny;nz=config.nz;nxy=nx*ny;n=nxy*nz;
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
        pressure=new double[n];rhs=new double[n];residual=new double[n];direction=new double[n];preconditioned=new double[n];product=new double[n];
        xm=new int[n];xp=new int[n];ym=new int[n];yp=new int[n];zm=new int[n];zp=new int[n];
        for(int[] neighbors:new int[][]{xm,xp,ym,yp,zm,zp})Arrays.fill(neighbors,-1);
        diagonal=new double[n];inverseLineDiagonal=new double[n];
        for(int id:active){int k=id/nxy,j=(id%nxy)/nx,i=id%nx;
            if(isFluid(i-1,j,k)){xm[id]=id-1;diagonal[id]+=cx;}
            if(isFluid(i+1,j,k)){xp[id]=id+1;diagonal[id]+=cx;}
            if(isFluid(i,j-1,k)){ym[id]=id-nx;diagonal[id]+=cy;}
            if(isFluid(i,j+1,k)){yp[id]=id+nx;diagonal[id]+=cy;}
            if(isFluid(i,j,k-1)){zm[id]=id-nxy;diagonal[id]+=cz;}
            if(isFluid(i,j,k+1)){zp[id]=id+nxy;diagonal[id]+=cz;}
            // Zero pressure at outlet faces, half a cell away from pressure centre.
            if((i==0&&uIn<0)||(i==nx-1&&uIn>0))diagonal[id]+=2*cx;
            if((j==0&&vIn<0)||(j==ny-1&&vIn>0))diagonal[id]+=2*cy;
            inverseLineDiagonal[id]=1/(diagonal[id]-(zm[id]>=0?cz*cz*inverseLineDiagonal[zm[id]]:0));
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
        for(Face f:new Face[]{u,v,w})for(int k=0;k<f.sz;k++)for(int j=0;j<f.sy;j++)for(int i=0;i<f.sx;i++){
            int id=f.index(i,j,k);
            if(f.type[id]==0)f.values[id]=0;
            else if(f.type[id]==2)f.values[id]=f.component==0?uIn:vIn;
            else if(f.type[id]==3){
                int ii=i,jj=j;
                if(f.component==0)ii=i==0?1:f.sx-2;
                if(f.component==1)jj=j==0?1:f.sy-2;
                f.values[id]=f.values[f.index(ii,jj,k)];
            }
        }
    }
    public double stableDt(){
        double[] max=new double[3];
        for(Face f:new Face[]{u,v,w})for(double value:f.values){if(!Double.isFinite(value))throw new ArithmeticException("Non-finite velocity");max[f.component]=Math.max(max[f.component],Math.abs(value));}
        return Math.min(config.dtMax,config.cfl/(max[0]/dx+max[1]/dy+max[2]/dz+2*config.viscosity*(cx+cy+cz)));
    }
    public void advance(double dt){
        if(!(dt>0)||!Double.isFinite(dt))throw new IllegalArgumentException("Invalid time step");
        applyBoundaries();
        double maxU=0,maxV=0,maxW=0;for(double q:u.values)maxU=Math.max(maxU,Math.abs(q));for(double q:v.values)maxV=Math.max(maxV,Math.abs(q));for(double q:w.values)maxW=Math.max(maxW,Math.abs(q));
        lastCfl=dt*(maxU/dx+maxV/dy+maxW/dz+2*config.viscosity*(cx+cy+cz));
        if(lastCfl>0.80000001)throw new ArithmeticException("Unstable requested step, combined CFL="+lastCfl);
        transport(u,dt);transport(v,dt);transport(w,dt);
        u.swap();v.swap();w.swap();applyBoundaries();project(dt);
        double d=0,norm=0;
        for(Face f:new Face[]{u,v,w})for(int id=0;id<f.values.length;id++)if(f.type[id]!=0){double q=f.values[id],delta=q-f.buffer[id];if(!Double.isFinite(q))throw new ArithmeticException("Non-finite velocity after projection");d+=delta*delta;norm+=q*q;}
        lastChange=Math.sqrt(d/Math.max(norm,1e-30));lastDt=dt;time+=dt;step++;
    }
    private void transport(Face f,double dt){
        System.arraycopy(f.values,0,f.buffer,0,f.values.length);
        for(int k=0;k<f.sz;k++)for(int j=0;j<f.sy;j++)for(int i=0;i<f.sx;i++){
            int id=f.index(i,j,k);if(f.type[id]!=1)continue;
            double q=f.values[id],ux,vy,wz;
            if(f.component==0){ux=q;vy=.25*(v.get(i-1,j,k)+v.get(i,j,k)+v.get(i-1,j+1,k)+v.get(i,j+1,k));wz=.25*(w.get(i-1,j,k)+w.get(i,j,k)+w.get(i-1,j,k+1)+w.get(i,j,k+1));}
            else if(f.component==1){vy=q;ux=.25*(u.get(i,j-1,k)+u.get(i+1,j-1,k)+u.get(i,j,k)+u.get(i+1,j,k));wz=.25*(w.get(i,j-1,k)+w.get(i,j,k)+w.get(i,j-1,k+1)+w.get(i,j,k+1));}
            else{wz=q;ux=.25*(u.get(i,j,k-1)+u.get(i+1,j,k-1)+u.get(i,j,k)+u.get(i+1,j,k));vy=.25*(v.get(i,j,k-1)+v.get(i,j+1,k-1)+v.get(i,j,k)+v.get(i,j+1,k));}
            double west=f.get(i-1,j,k),east=f.get(i+1,j,k),south=f.get(i,j-1,k),north=f.get(i,j+1,k),down=f.get(i,j,k-1),up=f.get(i,j,k+1);
            double advection=ux*(ux>=0?(q-west)/dx:(east-q)/dx)+vy*(vy>=0?(q-south)/dy:(north-q)/dy)+wz*(wz>=0?(q-down)/dz:(up-q)/dz);
            double laplacian=(east-2*q+west)*cx+(north-2*q+south)*cy+(up-2*q+down)*cz;
            f.buffer[id]=q+dt*(-advection+config.viscosity*laplacian);
        }
    }
    public double divergence(int i,int j,int k){return(u.values[u.index(i+1,j,k)]-u.values[u.index(i,j,k)])/dx+(v.values[v.index(i,j+1,k)]-v.values[v.index(i,j,k)])/dy+(w.values[w.index(i,j,k+1)]-w.values[w.index(i,j,k)])/dz;}
    public void project(double dt){
        Arrays.fill(rhs,0);
        for(int id:active){int k=id/nxy,j=(id%nxy)/nx,i=id%nx;rhs[id]=-divergence(i,j,k)/dt;}
        solvePressure(rhs,pressure);
        for(Face f:new Face[]{u,v,w})for(int k=0;k<f.sz;k++)for(int j=0;j<f.sy;j++)for(int i=0;i<f.sx;i++){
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
        }
        // Do not reapply outlet extrapolation here: it would destroy D u = 0.
    }
    public void applyPressureOperator(double[] input,double[] output){
        for(int id:active){double value=diagonal[id]*input[id];
            if(xm[id]>=0)value-=cx*input[xm[id]];if(xp[id]>=0)value-=cx*input[xp[id]];
            if(ym[id]>=0)value-=cy*input[ym[id]];if(yp[id]>=0)value-=cy*input[yp[id]];
            if(zm[id]>=0)value-=cz*input[zm[id]];if(zp[id]>=0)value-=cz*input[zp[id]];
            output[id]=value;
        }
    }
    private void precondition(double[] input,double[] output){
        for(int id:active)output[id]=(input[id]+(zm[id]>=0?cz*output[zm[id]]:0))*inverseLineDiagonal[id];
        for(int a=active.length-1;a>=0;a--){int id=active[a];if(zp[id]>=0)output[id]+=cz*inverseLineDiagonal[id]*output[zp[id]];}
    }
    /** PCG with a vertical-line block-Jacobi preconditioner. Fails instead of hiding non-convergence. */
    public void solvePressure(double[] b,double[] solution){
        double b2=0;for(int id:active)b2+=b[id]*b[id];
        if(b2<1e-40){Arrays.fill(solution,0);lastPressureIterations=0;lastPressureResidual=0;return;}
        applyPressureOperator(solution,product);double r2=0;
        for(int id:active){residual[id]=b[id]-product[id];r2+=residual[id]*residual[id];}
        double target=config.pressureTolerance*config.pressureTolerance*b2;
        lastPressureIterations=0;
        if(r2>target){
            precondition(residual,preconditioned);double rz=0;
            for(int id:active){direction[id]=preconditioned[id];rz+=residual[id]*preconditioned[id];}
            for(int iteration=1;iteration<=config.pressureMaxIterations;iteration++){
                applyPressureOperator(direction,product);double dAd=0;for(int id:active)dAd+=direction[id]*product[id];
                if(!(dAd>0)||!Double.isFinite(dAd))throw new ArithmeticException("Pressure operator lost positive definiteness");
                double alpha=rz/dAd;r2=0;
                for(int id:active){solution[id]+=alpha*direction[id];residual[id]-=alpha*product[id];r2+=residual[id]*residual[id];}
                lastPressureIterations=iteration;if(r2<=target)break;
                precondition(residual,preconditioned);double nextRz=0;for(int id:active)nextRz+=residual[id]*preconditioned[id];
                double beta=nextRz/rz;for(int id:active)direction[id]=preconditioned[id]+beta*direction[id];rz=nextRz;
            }
        }
        // Recompute true residual rather than relying only on recursive CG residual.
        applyPressureOperator(solution,product);r2=0;for(int id:active){residual[id]=b[id]-product[id];r2+=residual[id]*residual[id];}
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

