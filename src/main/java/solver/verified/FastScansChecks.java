package solver.verified;
import java.nio.file.*;import java.nio.charset.StandardCharsets;import java.util.*;
/** Bitwise fallback/fast traversal comparison, including parallel and aliased scratch paths. */
public final class FastScansChecks {
 private static int count;
 public static void main(String[] args)throws Exception {
  for(boolean compact:new boolean[]{false,true})for(double from:new double[]{0,75,135,270,315})check(24,22,24,from,compact,false);
  for(boolean compact:new boolean[]{false,true})for(double from:new double[]{0,135,270})check(72,70,64,from,compact,true);
  System.out.println("ALL FAST SCAN CHECKS PASSED ("+count+" grid/direction/memory combinations; init + 4 steps each)");
 }
 private static Terrain terrain(SimulationConfig c)throws Exception {
  Path p=Files.createTempFile("fast-scans-terrain-", ".csv");
  StringBuilder b=new StringBuilder("ix,iy,x_m,y_m,latitude,longitude,elevation_m\n");
  for(int j=0;j<=8;j++)for(int i=0;i<=8;i++){
   double x=-c.lengthX/2+c.lengthX*i/8,y=-c.lengthY/2+c.lengthY*j/8;
   double h=25+35*Math.exp(-(x*x+y*y)/(c.lengthX*c.lengthY*.06))+12*Math.sin(i*.9)*Math.cos(j*.7);
   b.append(String.format(Locale.ROOT,"%d,%d,%.12f,%.12f,%.12f,%.12f,%.12f%n",i,j,x,y,55.7+y/111320,49.0+x/62600,h));
  }
  Files.write(p,b.toString().getBytes(StandardCharsets.UTF_8));
  try{return Terrain.load(p);}finally{Files.delete(p);}
 }
 private static void check(int nx,int ny,int nz,double from,boolean compact,boolean mg)throws Exception {
  System.setProperty("wind.compact",Boolean.toString(compact));System.setProperty("wind.mg",Boolean.toString(mg));
  System.setProperty("wind.mg.interpolation","linear");System.setProperty("wind.mg.firstHorizontalFactor","2");
  System.setProperty("wind.mg.lineTileRows","0");
  SimulationConfig c=new SimulationConfig();c.nx=nx;c.ny=ny;c.nz=nz;c.lengthX=nx*20.8333333333;c.lengthY=ny*20.8333333333;c.zMin=5;c.zMax=5+nz*10;c.windFromDegrees=from;c.sliceAgl=15;c.pressureTolerance=1e-7;c.pressureMaxIterations=4000;
  Terrain t=terrain(c);
  System.setProperty("wind.fastScans","false");MacSolver a=new MacSolver(c,t);
  System.setProperty("wind.fastScans","true");MacSolver b=new MacSolver(c,t);
  Random random=new Random(531047);
  MacSolver.Face[] aa={a.u,a.v,a.w},bb={b.u,b.v,b.w};
  for(int component=0;component<3;component++){
   for(int id=0;id<aa[component].values.length;id++)if(aa[component].type[id]==1){double q=aa[component].values[id]+.3*(random.nextDouble()-.5);aa[component].values[id]=q;bb[component].values[id]=q;}
   Arrays.fill(aa[component].buffer,Double.NaN);Arrays.fill(bb[component].buffer,Double.NaN);
  }
  same(a.stableDt(),b.stableDt(),"initial stable dt");
  a.initialize();b.initialize();compare(a,b,"initialized");
  for(int step=0;step<4;step++){
   double da=a.stableDt(),db=b.stableDt();same(da,db,"stable dt");
   a.advance(da);b.advance(db);compare(a,b,"step "+step);
  }
  // Both paths must still reject a non-finite value, including a blocked face.
  int blocked=0;while(aa[0].type[blocked]!=0)blocked++;
  aa[0].values[blocked]=Double.NaN;bb[0].values[blocked]=Double.NaN;
  reject(a);reject(b);
  count++;System.out.printf(Locale.ROOT,"PASS nx=%d ny=%d nz=%d from=%.0f compact=%s MG=%s t=%.12g residual=%.12g%n",nx,ny,nz,from,compact,mg,a.time,a.lastPressureResidual);
 }
 private static void reject(MacSolver s){try{s.stableDt();throw new AssertionError("Non-finite blocked velocity accepted");}catch(ArithmeticException expected){}}
 private static void compare(MacSolver a,MacSolver b,String phase){
  same(a.pressure,b.pressure,phase+" pressure");same(a.rhs,b.rhs,phase+" rhs");
  same(a.u.values,b.u.values,phase+" u");same(a.v.values,b.v.values,phase+" v");same(a.w.values,b.w.values,phase+" w");
  same(a.u.buffer,b.u.buffer,phase+" u scratch");same(a.v.buffer,b.v.buffer,phase+" v scratch");same(a.w.buffer,b.w.buffer,phase+" w scratch");
  same(a.time,b.time,"time");same(a.lastDt,b.lastDt,"lastDt");same(a.lastCfl,b.lastCfl,"CFL");same(a.lastChange,b.lastChange,"lastChange");same(a.lastPressureResidual,b.lastPressureResidual,"residual");
  if(a.lastPressureIterations!=b.lastPressureIterations||a.step!=b.step)throw new AssertionError("Counters differ");
  for(int id=0;id<b.n;id++)if(!b.fluid[id]&&Double.doubleToRawLongBits(b.rhs[id])!=0)throw new AssertionError("Blocked RHS lost zero invariant");
 }
 private static void same(double[] a,double[] b,String label){if(a.length!=b.length)throw new AssertionError(label+" length");for(int i=0;i<a.length;i++)if(Double.doubleToRawLongBits(a[i])!=Double.doubleToRawLongBits(b[i]))throw new AssertionError(label+" at "+i+" expected "+a[i]+" actual "+b[i]);}
 private static void same(double a,double b,String label){if(Double.doubleToRawLongBits(a)!=Double.doubleToRawLongBits(b))throw new AssertionError(label+" expected "+a+" actual "+b);}
}
