package solver.verified;

import java.util.Arrays;

/**
 * Experimental fixed linear symmetric V-cycle for the MAC pressure matrix.
 * The physical fine-grid operator is unchanged. Cell-centred trilinear
 * interpolation P uses outlet odd extension and no-flux even extension.
 * Invalid coarse fluid nodes are omitted, with constant-preserving rescaling.
 * Restriction is exactly P^T. Positive coarse graph conductances are
 * rediscretized using aggregate face areas and centre distances; they need not
 * equal P^T A P for the symmetric V-cycle to be an SPD preconditioner.
 * Red/black vertical-line Gauss-Seidel
 * before correction is followed by black/red line Gauss-Seidel afterwards.
 * The smallest matrix has a direct Cholesky solve. Thus the preconditioner is
 * symmetric positive definite and is suitable for ordinary PCG.
 *
 * No fine-grid work array is allocated: the caller supplies distinct residual
 * and correction arrays. Correction may be the PCG matrix-product workspace.
 * Existing fluid/connectivity/Thomas-factor arrays are borrowed read-only.
 * Construction and apply are not reentrant; independent cases need independent
 * instances. Default first aggregates 4 x 4 x 2; later aggregates 2 x 2 x 2.
 * -Dwind.mg.lineTileRows=0 keeps the original sweep. A positive row count
 * finishes each independent same-color vertical tile before the next tile.
 * -Dwind.mg.regularPlanes=true skips transfer mask checks only on verified
 * fully active z planes; it stores O(nz) flags and is disabled by default.
 */
public final class LinearPressureMultigrid implements PressurePreconditioner {
    private final int nx,ny,nz,nxy,n,firstX,firstY,firstZ;
    private final boolean[] fluid;
    private final byte[] connectivity;
    private final double[] lineInverse;
    private final double cx,cy,cz;
    private final int lineTileRows;
    private final boolean regularPlanes=Boolean.getBoolean("wind.mg.regularPlanes");
    private final double[] diagonalLookup=new double[256];
    private final Level first;
    private final Transfer firstTransfer;
    private final boolean outletWest,outletEast,outletSouth,outletNorth;
    private long ownedBytes;
    private int levels;

    public LinearPressureMultigrid(int nx,int ny,int nz,boolean[] fluid,byte[] connectivity,
            double[] lineInverse,double cx,double cy,double cz) {
        this(nx,ny,nz,fluid,connectivity,lineInverse,cx,cy,cz,
                Integer.getInteger("wind.mg.firstHorizontalFactor",4));
    }

    public LinearPressureMultigrid(int nx,int ny,int nz,boolean[] fluid,byte[] connectivity,
            double[] lineInverse,double cx,double cy,double cz,int firstHorizontalFactor) {
        if(nx<1||ny<1||nz<1||(firstHorizontalFactor!=2&&firstHorizontalFactor!=4))
            throw new IllegalArgumentException("Multigrid needs positive dimensions and first factor 2 or 4");
        this.nx=nx;this.ny=ny;this.nz=nz;nxy=Math.multiplyExact(nx,ny);n=Math.multiplyExact(nxy,nz);
        if(fluid.length<n||connectivity.length<n||lineInverse.length<n||!(cx>0&&cy>0&&cz>0))
            throw new IllegalArgumentException("Invalid pressure matrix arrays or coefficients");
        this.fluid=fluid;this.connectivity=connectivity;this.lineInverse=lineInverse;
        this.cx=cx;this.cy=cy;this.cz=cz;
        lineTileRows=Integer.getInteger("wind.mg.lineTileRows",0);
        if(lineTileRows<0)throw new IllegalArgumentException("wind.mg.lineTileRows must be nonnegative");
        int top=(nz-1)*nxy;
        outletWest=(connectivity[top]&64)!=0;outletEast=(connectivity[top+nx-1]&64)!=0;
        outletSouth=(connectivity[top]&128)!=0;outletNorth=(connectivity[top+(ny-1)*nx]&128)!=0;
        for(int b=0;b<256;b++) {
            double d=0;
            if((b&1)!=0)d+=cx;if((b&2)!=0)d+=cx;
            if((b&4)!=0)d+=cy;if((b&8)!=0)d+=cy;
            if((b&16)!=0)d+=cz;if((b&32)!=0)d+=cz;
            if((b&64)!=0)d+=2*cx;if((b&128)!=0)d+=2*cy;
            diagonalLookup[b]=d;
        }
        firstX=Math.min(nx,firstHorizontalFactor);firstY=Math.min(ny,firstHorizontalFactor);firstZ=Math.min(nz,2);
        first=new Level(ceil(nx,firstX),ceil(ny,firstY),ceil(nz,firstZ));
        buildFirst();finish(first);
        firstTransfer=new Transfer(nx,ny,nz,firstX,firstY,firstZ,first,fluid,null);
    }

    /** Additional owned storage; excludes arrays borrowed from the fine solver. */
    public long ownedBytes(){return ownedBytes;}
    public int levelCount(){return levels;}
    public int firstHorizontalFactor(){return Math.max(firstX,firstY);}

    /** Conservative allocation-free bound, including object/array headers and
     * the temporary index map used only while constructing the direct solve. */
    public static long estimateOwnedBytes(int nx,int ny,int nz,int firstHorizontalFactor){
        if(nx<1||ny<1||nz<1||(firstHorizontalFactor!=2&&firstHorizontalFactor!=4))
            throw new IllegalArgumentException("Invalid multigrid dimensions/factor");
        long bytes=4096;
        int sourceNx=nx,sourceNy=ny,sourceNz=nz;
        nx=ceil(nx,Math.min(nx,firstHorizontalFactor));
        ny=ceil(ny,Math.min(ny,firstHorizontalFactor));nz=ceil(nz,Math.min(nz,2));
        for(;;){long count=Math.multiplyExact(Math.multiplyExact((long)nx,ny),nz);
            bytes=Math.addExact(bytes,Math.addExact(Math.multiplyExact(72L,count),512));
            int partitions=Math.min(GridThreads.THREADS,ny);
            bytes+=24L*(sourceNx+sourceNy+sourceNz)+16L*partitions*nx*nz+1024+64L*partitions;
            if(Boolean.getBoolean("wind.mg.regularPlanes"))
                bytes+=((64L+sourceNz+7)&~7L)+((64L+nz+7)&~7L);
            if(count<=128)return Math.addExact(bytes,8L*count*count+16L*count+256);
            sourceNx=nx;sourceNy=ny;sourceNz=nz;
            nx=ceil(nx,2);ny=ceil(ny,2);nz=ceil(nz,2);
        }
    }

    /** One fixed V-cycle, starting from zero; input remains unchanged. */
    public void apply(double[] input,double[] output) {
        if(input==output||input.length<n||output.length<n)
            throw new IllegalArgumentException("Distinct full fine residual and correction arrays required");
        // The opt-in tiled path initializes each column in its first solve.
        // The first red solve has zero horizontal neighbours; the following
        // black solve reads only newly completed red columns. Solid entries
        // are explicitly reset so the complete output still matches fill(0).
        boolean initialize=lineTileRows>0;
        if(!initialize)GridThreads.ranges(n,32768,(from,to)->Arrays.fill(output,from,to,0));
        smoothFine(input,output,0,initialize);smoothFine(input,output,1,initialize);
        // Transfer only invokes its source on active cells, including regular planes.
        firstTransfer.restrict((id,i,j,k)->input[id]-fineValue(output,id));
        cycle(first);
        firstTransfer.prolong(output);
        smoothFine(input,output,1,false);smoothFine(input,output,0,false);
    }

    /** Identical seven-point fine operator, provided for validation and timing. */
    public void multiply(double[] input,double[] output) {
        if(input==output)throw new IllegalArgumentException("Pressure product cannot alias input");
        GridThreads.ranges(n,32768,(from,to)->{
            for(int id=from;id<to;id++)output[id]=fluid[id]?fineValue(input,id):0;
        });
    }

    private double fineValue(double[] x,int id) {
        int b=connectivity[id]&255;double v=diagonalLookup[b]*x[id];
        if((b&1)!=0)v-=cx*x[id-1];if((b&2)!=0)v-=cx*x[id+1];
        if((b&4)!=0)v-=cy*x[id-nx];if((b&8)!=0)v-=cy*x[id+nx];
        if((b&16)!=0)v-=cz*x[id-nxy];if((b&32)!=0)v-=cz*x[id+nxy];
        return v;
    }

    private void smoothFine(double[] b,double[] x,int color,boolean initialize) {
        // Each task owns complete vertical columns. Same-color columns share
        // no horizontal matrix edges; the barrier between colors is essential.
        GridThreads.ranges(ny,8,(from,to)->{
            int rows=lineTileRows==0?to-from:lineTileRows;
            for(int tile=from;tile<to;){int last=tile+Math.min(rows,to-tile);
            for(int k=0;k<nz;k++)for(int j=tile;j<last;j++){
                int i0=(color-(j&1)+2)&1,base=(k*ny+j)*nx;
                for(int i=i0;i<nx;i+=2){int id=base+i;if(!fluid[id]){if(initialize)x[id]=0;continue;}
                    int mask=connectivity[id]&255;double v=b[id];
                    if(initialize&&color==0){
                        // All omitted terms are +0. Keep their signed-zero effect.
                        if((mask&15)!=0)v+=0.0;
                    }else{
                        if((mask&1)!=0)v+=cx*x[id-1];if((mask&2)!=0)v+=cx*x[id+1];
                        if((mask&4)!=0)v+=cy*x[id-nx];if((mask&8)!=0)v+=cy*x[id+nx];
                    }
                    if((mask&16)!=0)v+=cz*x[id-nxy];
                    x[id]=v*lineInverse[id];
                }
            }
            for(int k=nz-1;k>=0;k--)for(int j=tile;j<last;j++){
                int i0=(color-(j&1)+2)&1,base=(k*ny+j)*nx;
                for(int i=i0;i<nx;i+=2){int id=base+i;
                    if((connectivity[id]&32)!=0)x[id]+=cz*lineInverse[id]*x[id+nxy];
                }
            }
            tile=last;}
        });
    }

    private void buildFirst() {
        Level l=first;
        GridThreads.ranges(l.ny,4,(from,to)->{
            for(int K=0;K<l.nz;K++)for(int J=from;J<to;J++)for(int I=0;I<l.nx;I++){
                int c=(K*l.ny+J)*l.nx+I,x0=I*firstX,y0=J*firstY,z0=K*firstZ;
                int x1=Math.min(nx,x0+firstX),y1=Math.min(ny,y0+firstY),z1=Math.min(nz,z0+firstZ);
                double ex=0,ey=0,ez=0,ax=0,ay=0;
                for(int k=z0;k<z1;k++)for(int j=y0;j<y1;j++)for(int i=x0;i<x1;i++){
                    int id=(k*ny+j)*nx+i;if(!fluid[id])continue;int mask=connectivity[id]&255;
                    if(i==x1-1&&(mask&2)!=0)ex+=cx;
                    if(j==y1-1&&(mask&8)!=0)ey+=cy;
                    if(k==z1-1&&(mask&32)!=0)ez+=cz;
                    if((mask&64)!=0)ax+=2*cx;if((mask&128)!=0)ay+=2*cy;
                }
                l.ex[c]=ex/distance(nx,firstX,I);l.ey[c]=ey/distance(ny,firstY,J);l.ez[c]=ez/distance(nz,firstZ,K);
                l.anchorX[c]=ax/(x1-x0);l.anchorY[c]=ay/(y1-y0);
            }
        });
    }

    private void finish(Level l) {
        for(int k=0;k<l.nz;k++)for(int j=0;j<l.ny;j++)for(int i=0;i<l.nx;i++){
            int id=(k*l.ny+j)*l.nx+i;
            l.diagonal[id]=l.anchorX[id]+l.anchorY[id]+l.ex[id]+l.ey[id]+l.ez[id];
            if(i>0)l.diagonal[id]+=l.ex[id-1];if(j>0)l.diagonal[id]+=l.ey[id-l.nx];
            if(k>0)l.diagonal[id]+=l.ez[id-l.nxy];
            if(l.diagonal[id]>0){double down=k>0?l.ez[id-l.nxy]:0;
                double pivot=l.diagonal[id]-(down!=0?down*down*l.inverse[id-l.nxy]:0);
                if(!(pivot>0)||!Double.isFinite(pivot))throw new ArithmeticException("Nonpositive coarse line pivot");
                l.inverse[id]=1/pivot;
            }
        }
        if(l.n<=128){l.direct=new Cholesky(l);return;}
        l.fx=Math.min(2,l.nx);l.fy=Math.min(2,l.ny);l.fz=Math.min(2,l.nz);
        Level c=l.coarse=new Level(ceil(l.nx,l.fx),ceil(l.ny,l.fy),ceil(l.nz,l.fz));
        for(int K=0;K<c.nz;K++)for(int J=0;J<c.ny;J++)for(int I=0;I<c.nx;I++){
            int cid=(K*c.ny+J)*c.nx+I,x0=I*l.fx,y0=J*l.fy,z0=K*l.fz;
            int x1=Math.min(l.nx,x0+l.fx),y1=Math.min(l.ny,y0+l.fy),z1=Math.min(l.nz,z0+l.fz);
            double ex=0,ey=0,ez=0,ax=0,ay=0;
            for(int k=z0;k<z1;k++)for(int j=y0;j<y1;j++)for(int i=x0;i<x1;i++){
                int id=(k*l.ny+j)*l.nx+i;
                if(i==x1-1)ex+=l.ex[id];if(j==y1-1)ey+=l.ey[id];if(k==z1-1)ez+=l.ez[id];
                ax+=l.anchorX[id];ay+=l.anchorY[id];
            }
            c.ex[cid]=ex/distance(l.nx,l.fx,I);c.ey[cid]=ey/distance(l.ny,l.fy,J);c.ez[cid]=ez/distance(l.nz,l.fz,K);
            c.anchorX[cid]=ax/(x1-x0);c.anchorY[cid]=ay/(y1-y0);
        }
        finish(c);
        l.transfer=new Transfer(l.nx,l.ny,l.nz,l.fx,l.fy,l.fz,c,null,l.diagonal);
    }

    private void cycle(Level l) {
        boolean initialize=lineTileRows>0;
        if(!initialize||l.direct!=null)Arrays.fill(l.x,0);
        if(l.direct!=null){l.direct.solve(l.b,l.x);return;}
        smooth(l,0,initialize);smooth(l,1,initialize);
        Level c=l.coarse;
        l.transfer.restrict((id,i,j,k)->l.b[id]-value(l,l.x,i,j,k,id));
        cycle(c);
        l.transfer.prolong(l.x);
        smooth(l,1,false);smooth(l,0,false);
    }

    private static double value(Level l,double[] x,int i,int j,int k,int id) {
        double v=l.diagonal[id]*x[id];
        if(i>0)v-=l.ex[id-1]*x[id-1];if(i+1<l.nx)v-=l.ex[id]*x[id+1];
        if(j>0)v-=l.ey[id-l.nx]*x[id-l.nx];if(j+1<l.ny)v-=l.ey[id]*x[id+l.nx];
        if(k>0)v-=l.ez[id-l.nxy]*x[id-l.nxy];if(k+1<l.nz)v-=l.ez[id]*x[id+l.nxy];
        return v;
    }

    private void smooth(Level l,int color,boolean initialize) {
        GridThreads.ranges(l.ny,8,(from,to)->{
            int rows=lineTileRows==0?to-from:lineTileRows;
            for(int tile=from;tile<to;){int last=tile+Math.min(rows,to-tile);
            for(int k=0;k<l.nz;k++)for(int j=tile;j<last;j++){
                int i0=(color-(j&1)+2)&1,base=(k*l.ny+j)*l.nx;
                for(int i=i0;i<l.nx;i+=2){int id=base+i;if(l.diagonal[id]==0){if(initialize)l.x[id]=0;continue;}double v=l.b[id];
                    if(initialize&&color==0){
                        if(i>0||i+1<l.nx||j>0||j+1<l.ny)v+=0.0;
                    }else{
                        if(i>0)v+=l.ex[id-1]*l.x[id-1];if(i+1<l.nx)v+=l.ex[id]*l.x[id+1];
                        if(j>0)v+=l.ey[id-l.nx]*l.x[id-l.nx];if(j+1<l.ny)v+=l.ey[id]*l.x[id+l.nx];
                    }
                    if(k>0)v+=l.ez[id-l.nxy]*l.x[id-l.nxy];l.x[id]=v*l.inverse[id];
                }
            }
            for(int k=l.nz-2;k>=0;k--)for(int j=tile;j<last;j++){
                int i0=(color-(j&1)+2)&1,base=(k*l.ny+j)*l.nx;
                for(int i=i0;i<l.nx;i+=2){int id=base+i;l.x[id]+=l.ez[id]*l.inverse[id]*l.x[id+l.nxy];}
            }
            tile=last;}
        });
    }

    private static int ceil(int a,int b){return (a+b-1)/b;}
    private static double distance(int n,int factor,int aggregate){
        int width=Math.min(factor,n-aggregate*factor);
        int next=Math.min(factor,n-(aggregate+1)*factor);
        return next>0?.5*(width+next):width;
    }

    private final class Level {
        final int nx,ny,nz,nxy,n;
        final double[] ex,ey,ez,diagonal,inverse,b,x,anchorX,anchorY;
        int fx,fy,fz;Level coarse;Cholesky direct;Transfer transfer;
        Level(int nx,int ny,int nz){
            this.nx=nx;this.ny=ny;this.nz=nz;this.nxy=nx*ny;this.n=nxy*nz;
            ex=new double[n];ey=new double[n];ez=new double[n];diagonal=new double[n];
            inverse=new double[n];b=new double[n];x=new double[n];
            anchorX=new double[n];anchorY=new double[n];
            ownedBytes+=72L*n+9*24;levels++;
        }
    }

    @FunctionalInterface private interface ResidualSource {
        double at(int id,int i,int j,int k);
    }

    /** P and P^T share these exact weights, including terrain normalization.
     * Each restriction task owns a coarse y stripe and two private halo rows;
     * the deterministic halo reduction avoids atomic per-cell additions. */
    private final class Transfer {
        final int sx,sy,sz,sxy,fy,parts;
        final Level target;
        final Axis ax,ay,az;
        final boolean[] sourceFluid;
        final double[] sourceDiagonal;
        final double[][] lowerHalo,upperHalo;
        final boolean[] sourcePlanes,targetPlanes;
        Transfer(int sx,int sy,int sz,int fx,int fy,int fz,Level target,
                boolean[] sourceFluid,double[] sourceDiagonal){
            this.sx=sx;this.sy=sy;this.sz=sz;this.sxy=sx*sy;this.fy=fy;this.target=target;
            this.sourceFluid=sourceFluid;this.sourceDiagonal=sourceDiagonal;
            ax=new Axis(sx,fx,outletWest,outletEast);ay=new Axis(sy,fy,outletSouth,outletNorth);
            az=new Axis(sz,fz,false,false);
            parts=Math.min(GridThreads.THREADS,target.ny);
            lowerHalo=new double[parts][target.nx*target.nz];upperHalo=new double[parts][target.nx*target.nz];
            ownedBytes+=16L*parts*target.nx*target.nz+48L*parts+128;
            if(regularPlanes){
                sourcePlanes=new boolean[sz];targetPlanes=new boolean[target.nz];
                for(int k=0;k<sz;k++){
                    boolean full=true;for(int id=k*sxy,end=(k+1)*sxy;id<end;id++)if(!active(id)){full=false;break;}
                    sourcePlanes[k]=full;
                }
                for(int k=0;k<target.nz;k++){
                    boolean full=true;for(int id=k*target.nxy,end=(k+1)*target.nxy;id<end;id++)
                        if(!(target.diagonal[id]>0)){full=false;break;}
                    targetPlanes[k]=full;
                }
                ownedBytes+=sz+target.nz+48L;
            }else{sourcePlanes=null;targetPlanes=null;}
        }
        private boolean active(int id){return sourceFluid!=null?sourceFluid[id]:sourceDiagonal[id]>0;}
        void restrict(ResidualSource residual){
            Arrays.fill(target.b,0);
            GridThreads.ranges(parts,1,(partFrom,partTo)->{
                for(int part=partFrom;part<partTo;part++){
                    int firstRow=part*target.ny/parts,lastRow=(part+1)*target.ny/parts;
                    double[] lower=lowerHalo[part],upper=upperHalo[part];Arrays.fill(lower,0);Arrays.fill(upper,0);
                    for(int k=0;k<sz;k++)for(int j=firstRow*fy;j<Math.min(sy,lastRow*fy);j++){
                        int z0=az.lo[k],z1=az.hi[k],y0=ay.lo[j],y1=ay.hi[j],base=(k*sy+j)*sx;
                        boolean sourceFull=regularPlanes&&sourcePlanes[k];
                        boolean targetFull=regularPlanes&&targetPlanes[z0]&&targetPlanes[z1];
                        int r00=(z0*target.ny+y0)*target.nx,r01=(z0*target.ny+y1)*target.nx;
                        int r10=(z1*target.ny+y0)*target.nx,r11=(z1*target.ny+y1)*target.nx;
                        double yz00=ay.lowWeight[j]*az.lowWeight[k],yz01=ay.highWeight[j]*az.lowWeight[k];
                        double yz10=ay.lowWeight[j]*az.highWeight[k],yz11=ay.highWeight[j]*az.highWeight[k];
                        double yzTotal=(ay.lowWeight[j]+ay.highWeight[j])*(az.lowWeight[k]+az.highWeight[k]);
                        double[] destination0=y0<firstRow?lower:y0>=lastRow?upper:target.b;
                        double[] destination1=y1<firstRow?lower:y1>=lastRow?upper:target.b;
                        int d00=destination0==target.b?r00:z0*target.nx,d10=destination0==target.b?r10:z1*target.nx;
                        int d01=destination1==target.b?r01:z0*target.nx,d11=destination1==target.b?r11:z1*target.nx;
                        for(int i=0;i<sx;i++){
                            int id=base+i;if(!sourceFull&&!active(id))continue;double value=residual.at(id,i,j,k);if(value==0)continue;
                            int x0=ax.lo[i],x1=ax.hi[i];double wx0=ax.lowWeight[i],wx1=ax.highWeight[i];
                            double w000=wx0*yz00,w100=wx1*yz00,w010=wx0*yz01,w110=wx1*yz01;
                            double w001=wx0*yz10,w101=wx1*yz10,w011=wx0*yz11,w111=wx1*yz11;
                            double scale=value;
                            if(!targetFull&&!(target.diagonal[r00+x0]>0&&target.diagonal[r00+x1]>0&&target.diagonal[r01+x0]>0&&target.diagonal[r01+x1]>0
                                    &&target.diagonal[r10+x0]>0&&target.diagonal[r10+x1]>0&&target.diagonal[r11+x0]>0&&target.diagonal[r11+x1]>0)){
                                if(target.diagonal[r00+x0]==0)w000=0;if(target.diagonal[r00+x1]==0)w100=0;
                                if(target.diagonal[r01+x0]==0)w010=0;if(target.diagonal[r01+x1]==0)w110=0;
                                if(target.diagonal[r10+x0]==0)w001=0;if(target.diagonal[r10+x1]==0)w101=0;
                                if(target.diagonal[r11+x0]==0)w011=0;if(target.diagonal[r11+x1]==0)w111=0;
                                double valid=w000+w100+w010+w110+w001+w101+w011+w111;if(valid==0)continue;
                                scale*=yzTotal*(wx0+wx1)/valid;
                            }
                            destination0[d00+x0]+=scale*w000;destination0[d00+x1]+=scale*w100;
                            destination1[d01+x0]+=scale*w010;destination1[d01+x1]+=scale*w110;
                            destination0[d10+x0]+=scale*w001;destination0[d10+x1]+=scale*w101;
                            destination1[d11+x0]+=scale*w011;destination1[d11+x1]+=scale*w111;
                        }
                    }
                }
            });
            for(int part=0;part<parts;part++){
                int lowerRow=part*target.ny/parts-1,upperRow=(part+1)*target.ny/parts;
                for(int k=0;k<target.nz;k++)for(int i=0;i<target.nx;i++){
                    int halo=k*target.nx+i;
                    if(lowerRow>=0)target.b[(k*target.ny+lowerRow)*target.nx+i]+=lowerHalo[part][halo];
                    if(upperRow<target.ny)target.b[(k*target.ny+upperRow)*target.nx+i]+=upperHalo[part][halo];
                }
            }
        }
        void prolong(double[] output){
            GridThreads.ranges(sy,8,(from,to)->{
                for(int k=0;k<sz;k++)for(int j=from;j<to;j++){
                    int z0=az.lo[k],z1=az.hi[k],y0=ay.lo[j],y1=ay.hi[j],base=(k*sy+j)*sx;
                    boolean sourceFull=regularPlanes&&sourcePlanes[k];
                    boolean targetFull=regularPlanes&&targetPlanes[z0]&&targetPlanes[z1];
                    int r00=(z0*target.ny+y0)*target.nx,r01=(z0*target.ny+y1)*target.nx;
                    int r10=(z1*target.ny+y0)*target.nx,r11=(z1*target.ny+y1)*target.nx;
                    double yz00=ay.lowWeight[j]*az.lowWeight[k],yz01=ay.highWeight[j]*az.lowWeight[k];
                    double yz10=ay.lowWeight[j]*az.highWeight[k],yz11=ay.highWeight[j]*az.highWeight[k];
                    double yzTotal=(ay.lowWeight[j]+ay.highWeight[j])*(az.lowWeight[k]+az.highWeight[k]);
                    for(int i=0;i<sx;i++){
                        int id=base+i;if(!sourceFull&&!active(id))continue;
                        int x0=ax.lo[i],x1=ax.hi[i];double wx0=ax.lowWeight[i],wx1=ax.highWeight[i];
                        double w000=wx0*yz00,w100=wx1*yz00,w010=wx0*yz01,w110=wx1*yz01;
                        double w001=wx0*yz10,w101=wx1*yz10,w011=wx0*yz11,w111=wx1*yz11;
                        double scale=1;
                        if(!targetFull&&!(target.diagonal[r00+x0]>0&&target.diagonal[r00+x1]>0&&target.diagonal[r01+x0]>0&&target.diagonal[r01+x1]>0
                                &&target.diagonal[r10+x0]>0&&target.diagonal[r10+x1]>0&&target.diagonal[r11+x0]>0&&target.diagonal[r11+x1]>0)){
                            if(target.diagonal[r00+x0]==0)w000=0;if(target.diagonal[r00+x1]==0)w100=0;
                            if(target.diagonal[r01+x0]==0)w010=0;if(target.diagonal[r01+x1]==0)w110=0;
                            if(target.diagonal[r10+x0]==0)w001=0;if(target.diagonal[r10+x1]==0)w101=0;
                            if(target.diagonal[r11+x0]==0)w011=0;if(target.diagonal[r11+x1]==0)w111=0;
                            double valid=w000+w100+w010+w110+w001+w101+w011+w111;if(valid==0)continue;
                            scale=yzTotal*(wx0+wx1)/valid;
                        }
                        double weighted=w000*target.x[r00+x0]+w100*target.x[r00+x1]+w010*target.x[r01+x0]+w110*target.x[r01+x1]
                                +w001*target.x[r10+x0]+w101*target.x[r10+x1]+w011*target.x[r11+x0]+w111*target.x[r11+x1];
                        output[id]+=scale*weighted;
                    }
                }
            });
        }
    }

    /** Cell centres include a shortened final aggregate on odd dimensions. */
    private final class Axis {
        final int[] lo,hi;final double[] lowWeight,highWeight;
        Axis(int sourceN,int factor,boolean lowDirichlet,boolean highDirichlet){
            lo=new int[sourceN];hi=new int[sourceN];lowWeight=new double[sourceN];highWeight=new double[sourceN];
            int count=ceil(sourceN,factor);double[] centre=new double[count];
            for(int c=0;c<count;c++)centre[c]=c*factor+.5*Math.min(factor,sourceN-c*factor);
            for(int i=0;i<sourceN;i++){
                double x=i+.5;
                if(x<=centre[0]){lo[i]=hi[i]=0;lowWeight[i]=lowDirichlet?x/centre[0]:1;}
                else if(x>=centre[count-1]){lo[i]=hi[i]=count-1;lowWeight[i]=highDirichlet?(sourceN-x)/(sourceN-centre[count-1]):1;}
                else {
                    int c=Math.min(count-2,Math.max(0,(int)Math.floor((x-.5*factor)/factor)));
                    while(c>0&&centre[c]>x)c--;while(c+1<count-1&&centre[c+1]<x)c++;
                    lo[i]=c;hi[i]=c+1;highWeight[i]=(x-centre[c])/(centre[c+1]-centre[c]);lowWeight[i]=1-highWeight[i];
                }
            }
            ownedBytes+=24L*sourceN+96;
        }
        int index(int i,int branch){return branch==0?lo[i]:hi[i];}
        double weight(int i,int branch){return branch==0?lowWeight[i]:highWeight[i];}
        double total(int i){return lowWeight[i]+highWeight[i];}
    }

    private final class Cholesky {
        final int count;final int[] indices;final double[] lower,work;
        Cholesky(Level l){
            int count=0;for(double d:l.diagonal)if(d>0)count++;this.count=count;
            indices=new int[count];int[] map=new int[l.n];Arrays.fill(map,-1);
            for(int id=0,a=0;id<l.n;id++)if(l.diagonal[id]>0){indices[a]=id;map[id]=a++;}
            lower=new double[count*count];work=new double[count];ownedBytes+=8L*count*count+12L*count+72;
            for(int a=0;a<count;a++){
                int id=indices[a],i=id%l.nx,j=(id/l.nx)%l.ny,k=id/l.nxy;
                lower[a*count+a]=l.diagonal[id];
                if(i>0&&l.ex[id-1]>0)lower[a*count+map[id-1]]=-l.ex[id-1];
                if(j>0&&l.ey[id-l.nx]>0)lower[a*count+map[id-l.nx]]=-l.ey[id-l.nx];
                if(k>0&&l.ez[id-l.nxy]>0)lower[a*count+map[id-l.nxy]]=-l.ez[id-l.nxy];
            }
            for(int i=0;i<count;i++)for(int j=0;j<=i;j++){
                double v=lower[i*count+j];for(int k=0;k<j;k++)v-=lower[i*count+k]*lower[j*count+k];
                if(i==j){if(!(v>0)||!Double.isFinite(v))throw new ArithmeticException("Coarse Cholesky matrix is not SPD");lower[i*count+j]=Math.sqrt(v);}
                else lower[i*count+j]=v/lower[j*count+j];
            }
        }
        void solve(double[] b,double[] x){
            for(int i=0;i<count;i++){double v=b[indices[i]];for(int j=0;j<i;j++)v-=lower[i*count+j]*work[j];work[i]=v/lower[i*count+i];}
            for(int i=count-1;i>=0;i--){double v=work[i];for(int j=i+1;j<count;j++)v-=lower[j*count+i]*work[j];work[i]=v/lower[i*count+i];x[indices[i]]=work[i];}
        }
    }
}
