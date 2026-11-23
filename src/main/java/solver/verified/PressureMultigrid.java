package solver.verified;

import java.util.Arrays;

/**
 * Fixed linear, symmetric geometric-aggregation V-cycle for the MAC pressure
 * matrix. The physical fine-grid operator is unchanged. Each coarse matrix is
 * P^T A P, where P is piecewise constant on rectangular aggregates. Restriction
 * sums (never averages) the fine residual. Red/black vertical-line Gauss-Seidel
 * before correction is followed by black/red line Gauss-Seidel afterwards.
 * The smallest matrix has a direct Cholesky solve. Thus the preconditioner is
 * symmetric positive definite and is suitable for ordinary PCG.
 *
 * No fine-grid work array is allocated: the caller supplies distinct residual
 * and correction arrays. Correction may be the PCG matrix-product workspace.
 * Existing fluid/connectivity/Thomas-factor arrays are borrowed read-only.
 * Construction and apply are not reentrant; independent cases need independent
 * instances. Default first aggregates 4 x 4 x 2; later aggregates 2 x 2 x 2.
 */
public final class PressureMultigrid implements PressurePreconditioner {
    private final int nx,ny,nz,nxy,n,firstX,firstY,firstZ;
    private final boolean[] fluid;
    private final byte[] connectivity;
    private final double[] lineInverse;
    private final double cx,cy,cz;
    private final double[] diagonalLookup=new double[256];
    private final Level first;
    private final int coarseCycles=Math.max(1,Math.min(2,Integer.getInteger("wind.mg.coarseCycles",1)));
    private long ownedBytes;
    private int levels;

    public PressureMultigrid(int nx,int ny,int nz,boolean[] fluid,byte[] connectivity,
            double[] lineInverse,double cx,double cy,double cz) {
        this(nx,ny,nz,fluid,connectivity,lineInverse,cx,cy,cz,
                Integer.getInteger("wind.mg.firstHorizontalFactor",4));
    }

    public PressureMultigrid(int nx,int ny,int nz,boolean[] fluid,byte[] connectivity,
            double[] lineInverse,double cx,double cy,double cz,int firstHorizontalFactor) {
        if(nx<1||ny<1||nz<1||(firstHorizontalFactor!=2&&firstHorizontalFactor!=4))
            throw new IllegalArgumentException("Multigrid needs positive dimensions and first factor 2 or 4");
        this.nx=nx;this.ny=ny;this.nz=nz;nxy=Math.multiplyExact(nx,ny);n=Math.multiplyExact(nxy,nz);
        if(fluid.length<n||connectivity.length<n||lineInverse.length<n||!(cx>0&&cy>0&&cz>0))
            throw new IllegalArgumentException("Invalid pressure matrix arrays or coefficients");
        this.fluid=fluid;this.connectivity=connectivity;this.lineInverse=lineInverse;
        this.cx=cx;this.cy=cy;this.cz=cz;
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
        nx=ceil(nx,Math.min(nx,firstHorizontalFactor));
        ny=ceil(ny,Math.min(ny,firstHorizontalFactor));nz=ceil(nz,Math.min(nz,2));
        for(;;){long count=Math.multiplyExact(Math.multiplyExact((long)nx,ny),nz);
            bytes=Math.addExact(bytes,Math.addExact(Math.multiplyExact(56L,count),512));
            if(count<=128)return Math.addExact(bytes,8L*count*count+16L*count+256);
            nx=ceil(nx,2);ny=ceil(ny,2);nz=ceil(nz,2);
        }
    }

    /** One fixed V-cycle, starting from zero; input remains unchanged. */
    public void apply(double[] input,double[] output) {
        if(input==output||input.length<n||output.length<n)
            throw new IllegalArgumentException("Distinct full fine residual and correction arrays required");
        GridThreads.ranges(n,32768,(from,to)->Arrays.fill(output,from,to,0));
        smoothFine(input,output,0);smoothFine(input,output,1);
        restrictFine(input,output);
        cycle(first,true);
        prolongFine(output);
        smoothFine(input,output,1);smoothFine(input,output,0);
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

    private void smoothFine(double[] b,double[] x,int color) {
        // Each task owns complete vertical columns. Same-color columns share
        // no horizontal matrix edges; the barrier between colors is essential.
        GridThreads.ranges(ny,8,(from,to)->{
            for(int k=0;k<nz;k++)for(int j=from;j<to;j++){
                int i0=(color-(j&1)+2)&1,base=(k*ny+j)*nx;
                for(int i=i0;i<nx;i+=2){int id=base+i;if(!fluid[id])continue;
                    int mask=connectivity[id]&255;double v=b[id];
                    if((mask&1)!=0)v+=cx*x[id-1];if((mask&2)!=0)v+=cx*x[id+1];
                    if((mask&4)!=0)v+=cy*x[id-nx];if((mask&8)!=0)v+=cy*x[id+nx];
                    if((mask&16)!=0)v+=cz*x[id-nxy];
                    x[id]=v*lineInverse[id];
                }
            }
            for(int k=nz-1;k>=0;k--)for(int j=from;j<to;j++){
                int i0=(color-(j&1)+2)&1,base=(k*ny+j)*nx;
                for(int i=i0;i<nx;i+=2){int id=base+i;
                    if((connectivity[id]&32)!=0)x[id]+=cz*lineInverse[id]*x[id+nxy];
                }
            }
        });
    }

    private void buildFirst() {
        Level l=first;
        GridThreads.ranges(l.ny,4,(from,to)->{
            for(int K=0;K<l.nz;K++)for(int J=from;J<to;J++)for(int I=0;I<l.nx;I++){
                int c=(K*l.ny+J)*l.nx+I,x0=I*firstX,y0=J*firstY,z0=K*firstZ;
                int x1=Math.min(nx,x0+firstX),y1=Math.min(ny,y0+firstY),z1=Math.min(nz,z0+firstZ);
                double ex=0,ey=0,ez=0,mass=0;
                for(int k=z0;k<z1;k++)for(int j=y0;j<y1;j++)for(int i=x0;i<x1;i++){
                    int id=(k*ny+j)*nx+i;if(!fluid[id])continue;int mask=connectivity[id]&255;
                    if(i==x1-1&&(mask&2)!=0)ex+=cx;
                    if(j==y1-1&&(mask&8)!=0)ey+=cy;
                    if(k==z1-1&&(mask&32)!=0)ez+=cz;
                    if((mask&64)!=0)mass+=2*cx;if((mask&128)!=0)mass+=2*cy;
                }
                l.ex[c]=ex;l.ey[c]=ey;l.ez[c]=ez;l.diagonal[c]=mass;
            }
        });
    }

    private void finish(Level l) {
        for(int k=0;k<l.nz;k++)for(int j=0;j<l.ny;j++)for(int i=0;i<l.nx;i++){
            int id=(k*l.ny+j)*l.nx+i;
            l.diagonal[id]+=l.ex[id]+l.ey[id]+l.ez[id];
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
            double ex=0,ey=0,ez=0,mass=0;
            for(int k=z0;k<z1;k++)for(int j=y0;j<y1;j++)for(int i=x0;i<x1;i++){
                int id=(k*l.ny+j)*l.nx+i;
                if(i==x1-1)ex+=l.ex[id];if(j==y1-1)ey+=l.ey[id];if(k==z1-1)ez+=l.ez[id];
                double edge=l.ex[id]+l.ey[id]+l.ez[id];
                if(i>0)edge+=l.ex[id-1];if(j>0)edge+=l.ey[id-l.nx];if(k>0)edge+=l.ez[id-l.nxy];
                // Cancellation can produce roundoff at interior nodes. This
                // clamp only affects coarse preconditioning, never fine A.
                double m=l.diagonal[id]-edge;
                if(m>1e-13*l.diagonal[id])mass+=m;
            }
            c.ex[cid]=ex;c.ey[cid]=ey;c.ez[cid]=ez;c.diagonal[cid]=mass;
        }
        finish(c);
    }

    private void restrictFine(double[] b,double[] x) {
        Level l=first;
        GridThreads.ranges(l.ny,4,(from,to)->{
            for(int K=0;K<l.nz;K++)for(int J=from;J<to;J++)for(int I=0;I<l.nx;I++){
                int c=(K*l.ny+J)*l.nx+I;double sum=0;
                for(int k=K*firstZ;k<Math.min(nz,(K+1)*firstZ);k++)
                    for(int j=J*firstY;j<Math.min(ny,(J+1)*firstY);j++)
                        for(int i=I*firstX;i<Math.min(nx,(I+1)*firstX);i++){
                            int id=(k*ny+j)*nx+i;if(fluid[id])sum+=b[id]-fineValue(x,id);
                        }
                l.b[c]=sum;
            }
        });
    }

    private void prolongFine(double[] x) {
        Level l=first;
        GridThreads.ranges(l.ny,4,(from,to)->{
            for(int K=0;K<l.nz;K++)for(int J=from;J<to;J++)for(int I=0;I<l.nx;I++){
                double add=l.x[(K*l.ny+J)*l.nx+I];
                for(int k=K*firstZ;k<Math.min(nz,(K+1)*firstZ);k++)
                    for(int j=J*firstY;j<Math.min(ny,(J+1)*firstY);j++)
                        for(int i=I*firstX;i<Math.min(nx,(I+1)*firstX);i++){
                            int id=(k*ny+j)*nx+i;if(fluid[id])x[id]+=add;
                        }
            }
        });
    }

    private void cycle(Level l,boolean clear) {
        if(clear)Arrays.fill(l.x,0);
        if(l.direct!=null){l.direct.solve(l.b,l.x);return;}
        smooth(l,0);smooth(l,1);
        Level c=l.coarse;
        GridThreads.ranges(c.ny,4,(from,to)->{
            for(int K=0;K<c.nz;K++)for(int J=from;J<to;J++)for(int I=0;I<c.nx;I++){
                int cid=(K*c.ny+J)*c.nx+I;double sum=0;
                for(int k=K*l.fz;k<Math.min(l.nz,(K+1)*l.fz);k++)
                    for(int j=J*l.fy;j<Math.min(l.ny,(J+1)*l.fy);j++)
                        for(int i=I*l.fx;i<Math.min(l.nx,(I+1)*l.fx);i++){
                            int id=(k*l.ny+j)*l.nx+i;if(l.diagonal[id]>0)sum+=l.b[id]-value(l,l.x,i,j,k,id);
                        }
                c.b[cid]=sum;
            }
        });
        cycle(c,true);
        if(coarseCycles==2&&c.direct==null)cycle(c,false);
        GridThreads.ranges(c.ny,4,(from,to)->{
            for(int K=0;K<c.nz;K++)for(int J=from;J<to;J++)for(int I=0;I<c.nx;I++){
                double add=c.x[(K*c.ny+J)*c.nx+I];
                for(int k=K*l.fz;k<Math.min(l.nz,(K+1)*l.fz);k++)
                    for(int j=J*l.fy;j<Math.min(l.ny,(J+1)*l.fy);j++)
                        for(int i=I*l.fx;i<Math.min(l.nx,(I+1)*l.fx);i++){
                            int id=(k*l.ny+j)*l.nx+i;if(l.diagonal[id]>0)l.x[id]+=add;
                        }
            }
        });
        smooth(l,1);smooth(l,0);
    }

    private static double value(Level l,double[] x,int i,int j,int k,int id) {
        double v=l.diagonal[id]*x[id];
        if(i>0)v-=l.ex[id-1]*x[id-1];if(i+1<l.nx)v-=l.ex[id]*x[id+1];
        if(j>0)v-=l.ey[id-l.nx]*x[id-l.nx];if(j+1<l.ny)v-=l.ey[id]*x[id+l.nx];
        if(k>0)v-=l.ez[id-l.nxy]*x[id-l.nxy];if(k+1<l.nz)v-=l.ez[id]*x[id+l.nxy];
        return v;
    }

    private static void smooth(Level l,int color) {
        GridThreads.ranges(l.ny,8,(from,to)->{
            for(int k=0;k<l.nz;k++)for(int j=from;j<to;j++){
                int i0=(color-(j&1)+2)&1,base=(k*l.ny+j)*l.nx;
                for(int i=i0;i<l.nx;i+=2){int id=base+i;if(l.diagonal[id]==0)continue;double v=l.b[id];
                    if(i>0)v+=l.ex[id-1]*l.x[id-1];if(i+1<l.nx)v+=l.ex[id]*l.x[id+1];
                    if(j>0)v+=l.ey[id-l.nx]*l.x[id-l.nx];if(j+1<l.ny)v+=l.ey[id]*l.x[id+l.nx];
                    if(k>0)v+=l.ez[id-l.nxy]*l.x[id-l.nxy];l.x[id]=v*l.inverse[id];
                }
            }
            for(int k=l.nz-2;k>=0;k--)for(int j=from;j<to;j++){
                int i0=(color-(j&1)+2)&1,base=(k*l.ny+j)*l.nx;
                for(int i=i0;i<l.nx;i+=2){int id=base+i;l.x[id]+=l.ez[id]*l.inverse[id]*l.x[id+l.nxy];}
            }
        });
    }

    private static int ceil(int a,int b){return (a+b-1)/b;}

    private final class Level {
        final int nx,ny,nz,nxy,n;
        final double[] ex,ey,ez,diagonal,inverse,b,x;
        int fx,fy,fz;Level coarse;Cholesky direct;
        Level(int nx,int ny,int nz){
            this.nx=nx;this.ny=ny;this.nz=nz;this.nxy=nx*ny;this.n=nxy*nz;
            ex=new double[n];ey=new double[n];ez=new double[n];diagonal=new double[n];
            inverse=new double[n];b=new double[n];x=new double[n];
            ownedBytes+=56L*n+7*24;levels++;
        }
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
