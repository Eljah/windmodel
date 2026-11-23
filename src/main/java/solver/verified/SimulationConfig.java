package solver.verified;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** All lengths are metres, times seconds, velocities m/s and pressure is p/rho. */
public final class SimulationConfig {
    public int nx=64, ny=64, nz=48, maxSteps=10000, pressureMaxIterations=1000, outputEvery=25;
    public double lengthX=10000, lengthY=10000, zMin=0, zMax=720;
    public double speed=10, windFromDegrees=135, viscosity=0.45, density=1.225;
    public double endTime=1800, dtMax=4, cfl=0.45, pressureTolerance=1e-7, sliceAgl=50;
    /** Optional fixed horizontal slice for yacht-mast maps; NaN disables it. */
    public double mastHeight=Double.NaN, waterLevel=45, waterMaskMaxTerrain=45.5;
    public boolean exportVolume=true, renderResults=true;
    public boolean freeSlipBottom=false;
    public String caseName="uslon-legacy45", terrainFile="data/uslon/verkhny_uslon_dem_129.csv";
    public String output="results/uslon-legacy45";
    /** Optional external water classification, with its own raster dimensions. */
    public String waterMaskFile="";
    public int waterMaskNx=0, waterMaskNy=0;

    public static SimulationConfig load(Path path) throws IOException {
        Properties p=new Properties();
        try(Reader r=Files.newBufferedReader(path, StandardCharsets.UTF_8)){p.load(r);}
        SimulationConfig c=new SimulationConfig();
        c.nx=integer(p,"nx",c.nx); c.ny=integer(p,"ny",c.ny); c.nz=integer(p,"nz",c.nz);
        c.maxSteps=integer(p,"max_steps",c.maxSteps); c.pressureMaxIterations=integer(p,"pressure_max_iterations",c.pressureMaxIterations);
        c.outputEvery=integer(p,"output_every",c.outputEvery);
        c.lengthX=number(p,"length_x_m",c.lengthX); c.lengthY=number(p,"length_y_m",c.lengthY);
        c.zMin=number(p,"z_min_m",c.zMin); c.zMax=number(p,"z_max_m",c.zMax);
        c.speed=number(p,"wind_speed_mps",c.speed); c.windFromDegrees=number(p,"wind_from_deg",c.windFromDegrees);
        c.viscosity=number(p,"nu_m2ps",c.viscosity); c.density=number(p,"density_kgpm3",c.density);
        c.endTime=number(p,"end_time_s",c.endTime); c.dtMax=number(p,"dt_max_s",c.dtMax);
        c.cfl=number(p,"cfl",c.cfl); c.pressureTolerance=number(p,"pressure_relative_tolerance",c.pressureTolerance);
        c.sliceAgl=number(p,"slice_agl_m",c.sliceAgl);
        c.mastHeight=number(p,"mast_height_m",c.mastHeight);
        c.waterLevel=number(p,"water_level_m",c.waterLevel);
        c.waterMaskMaxTerrain=number(p,"water_mask_max_terrain_m",c.waterMaskMaxTerrain);
        c.exportVolume=bool(p,"export_volume",c.exportVolume);
        c.renderResults=bool(p,"render_results",c.renderResults);
        c.caseName=p.getProperty("case_name",c.caseName); c.terrainFile=p.getProperty("terrain_csv",c.terrainFile);
        c.output=p.getProperty("output",c.output);
        c.waterMaskFile=p.getProperty("water_mask_file",c.waterMaskFile).trim();
        c.waterMaskNx=integer(p,"water_mask_nx",c.waterMaskNx);
        c.waterMaskNy=integer(p,"water_mask_ny",c.waterMaskNy);
        c.validate(); return c;
    }
    private static double number(Properties p,String key,double fallback){return Double.parseDouble(p.getProperty(key,Double.toString(fallback)));}
    private static int integer(Properties p,String key,int fallback){return Integer.parseInt(p.getProperty(key,Integer.toString(fallback)));}
    private static boolean bool(Properties p,String key,boolean fallback){
        String value=p.getProperty(key,Boolean.toString(fallback)).trim();
        if(!value.equalsIgnoreCase("true")&&!value.equalsIgnoreCase("false"))throw new IllegalArgumentException("Expected true or false for "+key);
        return Boolean.parseBoolean(value);
    }
    public double east(){double v=-speed*Math.sin(Math.toRadians(windFromDegrees));return Math.abs(v)<1e-12?0:v;}
    public double north(){double v=-speed*Math.cos(Math.toRadians(windFromDegrees));return Math.abs(v)<1e-12?0:v;}
    public void validate(){
        GridResources.validateDimensions(nx,ny,nz);
        if(waterMaskFile==null)throw new IllegalArgumentException("water_mask_file must not be null");
        if(!waterMaskFile.isEmpty()&&(waterMaskNx<1||waterMaskNy<1
                ||(long)waterMaskNx*waterMaskNy>GridResources.MAX_ARRAY_LENGTH))
            throw new IllegalArgumentException("External water mask dimensions must be positive and fit one Java array");
        double[] finite={lengthX,lengthY,zMin,zMax,speed,windFromDegrees,viscosity,density,endTime,dtMax,cfl,pressureTolerance,sliceAgl};
        for(double value:finite)if(!Double.isFinite(value))throw new IllegalArgumentException("Non-finite configuration value");
        if(lengthX<=0||lengthY<=0||zMax<=zMin||speed<=0||viscosity<0||density<=0||endTime<=0||dtMax<=0||cfl<=0||cfl>0.8||pressureTolerance<=0||pressureTolerance>=0.01||sliceAgl<=0||maxSteps<=0||pressureMaxIterations<=0||outputEvery<=0)
            throw new IllegalArgumentException("Invalid physical or numerical configuration");
        if(!Double.isNaN(mastHeight)&&(!Double.isFinite(mastHeight)||mastHeight<=0||!Double.isFinite(waterLevel)||!Double.isFinite(waterMaskMaxTerrain)||waterMaskMaxTerrain<waterLevel||waterLevel+mastHeight<=waterMaskMaxTerrain||waterLevel+mastHeight>=zMax))
            throw new IllegalArgumentException("Invalid mast-height plane or DEM water mask");
        windFromDegrees=(windFromDegrees%360+360)%360;
    }
}

