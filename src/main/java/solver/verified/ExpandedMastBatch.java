package solver.verified;

import java.io.IOException;
import java.io.Reader;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Independent expanded-domain scenarios. Default action only prepares configurations.
 * Run after checking resources: --run --heap-mib 16384. Reduced grids/times are diagnostics.
 */
public final class ExpandedMastBatch {
    private static final String MANIFEST = "SHA256SUMS.txt";
    private static final String[] REQUIRED_OUTPUTS = {
        "case.properties", "metadata.properties", "diagnostics.csv", "summary.json",
        "terrain.csv", "slice.csv", "section.csv", "mast-water.csv", "mast-summary.json",
        "run.log", "COMPLETED", "expanded-batch.properties"
    };

    private ExpandedMastBatch() { }

    public static void main(String[] args) throws Exception {
        int grid=1056, only=-1, heap=16384; double endTime=1800; boolean run=false,render=false;
        for(int i=0;i<args.length;i++) {
            switch(args[i]) {
                case "--grid": grid=Integer.parseInt(args[++i]); break;
                case "--only": only=Integer.parseInt(args[++i]); break;
                case "--heap-mib": heap=Integer.parseInt(args[++i]); break;
                case "--end-time": endTime=Double.parseDouble(args[++i]); break;
                case "--run": run=true; break;
                case "--render": render=true; break;
                case "--prepare-only": break;
                default: throw new IllegalArgumentException("Unknown option: "+args[i]);
            }
        }
        if(grid<4||grid>1056||1056%grid!=0||only>=360||only< -1||(only>=0&&only%15!=0)||heap<512||!Double.isFinite(endTime)||endTime<=0)
            throw new IllegalArgumentException("Grid must divide 1056; direction must be 0,15,...345; heap >=512 MiB; time positive");
        if(render&&(!run||only>=0||grid!=1056||endTime!=1800))throw new IllegalArgumentException("--render requires the complete 24-direction fine-grid 1800-second run");
        String tag="g"+grid+(endTime==1800?"":"-t"+Double.toString(endTime).replace('.','_'));
        Path cases=Paths.get("cases/uslon-expanded-mast15",tag);
        Path results=Paths.get("results/uslon-expanded-mast15",tag);
        Files.createDirectories(cases);
        for(int angle=0;angle<360;angle+=15) {
            Path cfg=cases.resolve(String.format(Locale.ROOT,"from-%03d.properties",angle));
            String text=config(grid,angle,endTime,results);
            if(!Files.exists(cfg)||!Files.readString(cfg).equals(text)) Files.writeString(cfg,text,StandardCharsets.UTF_8);
        }
        System.out.printf(Locale.ROOT,"Prepared 24 independent cases, %dx%dx72, 22000x22000 m, dx=%.9f m, t=%.3f s. Results are NOT computed by preparation.%n",grid,grid,22000.0/grid,endTime);
        if(grid!=1056||endTime!=1800) System.out.println("DIAGNOSTIC CONFIGURATION: not the requested fine-grid 1800-second atlas.");
        if(!run) return;
        Path java=Paths.get(System.getProperty("java.home"),"bin",System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")?"java.exe":"java");
        String codeHash=codeFingerprint();
        String runtimeHash=runtimeFingerprint();
        String terrainHash=WindSimulation.sha256(Paths.get("data/uslon-expanded/verkhny_uslon_expanded_dem_1057.csv"));
        String maskHash=WindSimulation.sha256(Paths.get("data/uslon-expanded/water_mask_1056.u8"));
        int completed=0;
        Files.createDirectories(results);
        for(int angle=0;angle<360;angle+=15) {
            if(only>=0&&only!=angle)continue;
            writeBatchStatus(results,"running",angle,completed,only<0?24:1);
            Path cfg=cases.resolve(String.format(Locale.ROOT,"from-%03d.properties",angle));
            Path out=results.resolve(String.format(Locale.ROOT,"d%03d",angle));
            Path receipt=out.resolve("expanded-batch.properties");
            String configHash=WindSimulation.sha256(cfg);
            if(Files.exists(out.resolve("COMPLETED"))) {
                Properties p=new Properties();
                if(Files.isRegularFile(receipt))try(Reader r=Files.newBufferedReader(receipt)){p.load(r);}
                if(configHash.equals(p.getProperty("config_sha256"))&&codeHash.equals(p.getProperty("code_sha256"))&&terrainHash.equals(p.getProperty("terrain_sha256"))&&maskHash.equals(p.getProperty("water_mask_sha256"))&&runtimeHash.equals(p.getProperty("runtime_sha256"))) {
                    verifyOutputManifest(out);
                    completed++;System.out.printf("Reusing checked completed direction %03d%n",angle);continue;
                }
                throw new IOException("Existing result provenance differs; preserve it and choose a new results directory: "+out);
            }
            if(Files.exists(out.resolve("summary.json")))throw new IOException("Incomplete result needs inspection: "+out);
            Files.createDirectories(out);
            java.util.List<String> command=new java.util.ArrayList<>();
            command.add(java.toString());command.add("-Xmx"+heap+"m");command.add("-Djava.awt.headless=true");
            for(String argument:ManagementFactory.getRuntimeMXBean().getInputArguments())
                if(argument.equals("-XX:+UseSerialGC")||argument.startsWith("-XX:NewSize=")||argument.startsWith("-XX:MaxNewSize=")||argument.startsWith("-XX:MinHeapFreeRatio=")||argument.startsWith("-XX:MaxHeapFreeRatio="))command.add(argument);
            for(String key:System.getProperties().stringPropertyNames())if(key.startsWith("wind."))
                command.add("-D"+key+"="+System.getProperty(key));
            command.add("-cp");command.add(System.getProperty("java.class.path"));
            command.add(WindSimulation.class.getName());command.add(cfg.toString());
            ProcessBuilder b=new ProcessBuilder(command);
            b.redirectErrorStream(true); b.redirectOutput(out.resolve("run.log").toFile());
            Process child=b.start();
            Thread hook=new Thread(child::destroy,"expanded-case-cleanup"); Runtime.getRuntime().addShutdownHook(hook);
            int status;
            try{status=child.waitFor();}finally{Runtime.getRuntime().removeShutdownHook(hook);}
            if(status!=0||!Files.exists(out.resolve("COMPLETED"))){writeBatchStatus(results,"failed",angle,completed,only<0?24:1);throw new IOException("Direction "+angle+" did not complete; inspect "+out.resolve("run.log"));}
            Files.writeString(receipt,"config_sha256="+configHash+"\ncode_sha256="+codeHash+"\nterrain_sha256="+terrainHash+"\nwater_mask_sha256="+maskHash+"\nruntime_sha256="+runtimeHash+"\n",StandardCharsets.UTF_8);
            // The child's redirected run.log is closed only after waitFor().
            // Include its last message, COMPLETED and the batch receipt in the final manifest.
            refreshOutputManifest(out);
            completed++;
            System.out.printf("Completed direction %03d%n",angle);
        }
        if(render){
            writeBatchStatus(results,"rendering",-1,completed,24);
            Process pictures=new ProcessBuilder(java.toString(),"-Xmx1g","-Djava.awt.headless=true","-cp",System.getProperty("java.class.path"),ExpandedAtlasRenderer.class.getName(),results.toString()).inheritIO().start();
            if(pictures.waitFor()!=0){writeBatchStatus(results,"render_failed",-1,completed,24);throw new IOException("Numerical cases completed but atlas rendering failed");}
        }
        writeBatchStatus(results,"completed",-1,completed,only<0?24:1);
    }

    private static void writeBatchStatus(Path root,String status,int direction,int completed,int total) throws IOException {
        Path tmp=root.resolve("batch-status.json.tmp"),dest=root.resolve("batch-status.json");
        Files.writeString(tmp,"{\n  \"status\": \""+status+"\",\n  \"current_direction_deg\": "+direction+",\n  \"completed_directions\": "+completed+",\n  \"total_directions\": "+total+",\n  \"updated_utc\": \""+java.time.Instant.now()+"\"\n}\n",StandardCharsets.UTF_8);
        Files.move(tmp,dest,StandardCopyOption.REPLACE_EXISTING);
    }

    /** Finalizes checksums only after the child has exited and the receipt is written. */
    static void refreshOutputManifest(Path directory) throws Exception {
        requireOutputs(directory);
        Path manifest = directory.resolve(MANIFEST);
        Path temporary = directory.resolve(MANIFEST + ".tmp");
        StringBuilder text = new StringBuilder();
        try (Stream<Path> paths = Files.list(directory)) {
            for (Path file : paths.filter(Files::isRegularFile)
                    .filter(p -> !p.equals(manifest) && !p.equals(temporary))
                    .sorted().collect(Collectors.toList())) {
                text.append(WindSimulation.sha256(file)).append("  ")
                        .append(file.getFileName()).append('\n');
            }
        }
        Files.writeString(temporary, text, StandardCharsets.UTF_8);
        try {
            Files.move(temporary, manifest, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary, manifest, StandardCopyOption.REPLACE_EXISTING);
        }
        verifyOutputManifest(directory);
    }

    /** A completion marker and matching inputs are insufficient if an output was lost or changed. */
    static void verifyOutputManifest(Path directory) throws Exception {
        requireOutputs(directory);
        Path manifest = directory.resolve(MANIFEST);
        if (!Files.isRegularFile(manifest) || Files.size(manifest) == 0) {
            throw new IOException("Missing or empty output manifest: " + manifest);
        }
        Map<String, String> expected = new HashMap<>();
        for (String line : Files.readAllLines(manifest, StandardCharsets.UTF_8)) {
            String[] parts = line.split("  ", 2);
            if (parts.length != 2 || !parts[0].matches("[0-9a-fA-F]{64}")
                    || parts[1].isEmpty() || parts[1].contains("/") || parts[1].contains("\\")
                    || parts[1].equals(".") || parts[1].equals("..")
                    || parts[1].equals(MANIFEST) || parts[1].equals(MANIFEST + ".tmp")
                    || expected.put(parts[1], parts[0]) != null) {
                throw new IOException("Malformed or duplicate output checksum in " + manifest);
            }
            Path file = directory.resolve(parts[1]);
            if (!Files.isRegularFile(file)) throw new IOException("Missing checksummed output: " + file);
            if (!WindSimulation.sha256(file).equalsIgnoreCase(parts[0])) {
                throw new IOException("Output SHA-256 mismatch: " + file);
            }
        }
        for (String name : REQUIRED_OUTPUTS) {
            if (!expected.containsKey(name)) {
                throw new IOException("Required output is absent from checksum manifest: " + name);
            }
        }
    }

    private static void requireOutputs(Path directory) throws IOException {
        for (String name : REQUIRED_OUTPUTS) {
            Path file = directory.resolve(name);
            if (!Files.isRegularFile(file) || Files.size(file) == 0) {
                throw new IOException("Missing or empty completed output: " + file);
            }
        }
    }

    private static String codeFingerprint() throws Exception {
        Path code=Paths.get(ExpandedMastBatch.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        if(Files.isRegularFile(code))return WindSimulation.sha256(code);
        java.security.MessageDigest md=java.security.MessageDigest.getInstance("SHA-256");
        try(java.util.stream.Stream<Path> paths=Files.walk(code)) {
            for(Path p:(Iterable<Path>)paths.filter(Files::isRegularFile).sorted()::iterator) {
                md.update(code.relativize(p).toString().getBytes(StandardCharsets.UTF_8));
                md.update(Files.readAllBytes(p));
            }
        }
        StringBuilder hex=new StringBuilder();for(byte b:md.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
        return hex.toString();
    }
    private static String runtimeFingerprint() throws Exception {
        java.security.MessageDigest md=java.security.MessageDigest.getInstance("SHA-256");
        java.util.List<String> names=new java.util.ArrayList<>(System.getProperties().stringPropertyNames());
        java.util.Collections.sort(names);
        for(String key:names)if(key.startsWith("wind."))md.update((key+"="+System.getProperty(key)+"\n").getBytes(StandardCharsets.UTF_8));
        StringBuilder hex=new StringBuilder();for(byte b:md.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
        return hex.toString();
    }

    private static String config(int grid,int angle,double endTime,Path results) {
        return "# New numerical simulation; prepared parameters are not computed results.\n"
            +"case_name=uslon-expanded-mast15-g"+grid+"-from-"+angle+"\n"
            +"terrain_csv=data/uslon-expanded/verkhny_uslon_expanded_dem_1057.csv\n"
            +"output="+results.toString().replace('\\','/')+String.format(Locale.ROOT,"/d%03d\n",angle)
            +"nx="+grid+"\nny="+grid+"\nnz=72\nlength_x_m=22000\nlength_y_m=22000\n"
            +"z_min_m=5\nz_max_m=725\nwind_speed_mps=10\nwind_from_deg="+angle+"\n"
            +"nu_m2ps=0.45\ndensity_kgpm3=1.225\nend_time_s="+endTime+"\ndt_max_s=4\ncfl=0.45\n"
            +"pressure_relative_tolerance=1e-7\npressure_max_iterations=10000\nmax_steps=200000\noutput_every=10\n"
            +"slice_agl_m=15\nmast_height_m=15\nwater_level_m=45\nwater_mask_max_terrain_m=45.5\n"
            +"water_mask_file=data/uslon-expanded/water_mask_1056.u8\nwater_mask_nx=1056\nwater_mask_ny=1056\n"
            +"export_volume=false\nrender_results=false\n";
    }
}
