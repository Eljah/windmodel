package solver.verified;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Independent expanded-domain scenarios. Default action only prepares configurations.
 * Run after checking resources: --run --heap-mib 16384. Reduced grids/times are diagnostics.
 */
public final class ExpandedMastBatch {
    private static final String MANIFEST = "SHA256SUMS.txt";
    private static final String NUMERICAL_MANIFEST = "NUMERICAL_SHA256SUMS.txt";
    private static final String RECEIPT = "expanded-batch.properties";
    private static final String[] RECEIPT_HASHES = {
        "config_sha256", "code_sha256", "terrain_sha256", "water_mask_sha256", "runtime_sha256"
    };
    private static final String[] NUMERICAL_OUTPUTS = {
        "case.properties", "metadata.properties", "diagnostics.csv", "summary.json",
        "terrain.csv", "slice.csv", "section.csv", "mast-water.csv", "mast-summary.json"
    };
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
        if(!run){prepareCases(grid,endTime,cases,results);return;}
        Files.createDirectories(results);
        int exitStatus;
        // The file's existence is not a lock. The OS releases this lock after a
        // crash; preparation and final rendering also remain under ownership.
        try(FileChannel channel=FileChannel.open(results.resolve(".batch.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE)){
            FileLock ownership=tryLock(channel);
            if(ownership==null){System.out.println("Already running: another batch owns "+results.toAbsolutePath());exitStatus=76;}
            else try(FileLock held=ownership){
                prepareCases(grid,endTime,cases,results);
                exitStatus=runBatch(only,heap,render,cases,results);
            }
        }
        if(exitStatus!=0)System.exit(exitStatus);
    }

    private static void prepareCases(int grid,double endTime,Path cases,Path results)throws IOException{
        Files.createDirectories(cases);
        for(int angle=0;angle<360;angle+=15) {
            Path cfg=cases.resolve(String.format(Locale.ROOT,"from-%03d.properties",angle));
            String text=config(grid,angle,endTime,results);
            if(!Files.exists(cfg)||!Files.readString(cfg).equals(text)) Files.writeString(cfg,text,StandardCharsets.UTF_8);
        }
        System.out.printf(Locale.ROOT,"Prepared 24 independent cases, %dx%dx72, 22000x22000 m, dx=%.9f m, t=%.3f s. Results are NOT computed by preparation.%n",grid,grid,22000.0/grid,endTime);
        if(grid!=1056||endTime!=1800) System.out.println("DIAGNOSTIC CONFIGURATION: not the requested fine-grid 1800-second atlas.");
    }

    private static int runBatch(int only,int heap,boolean render,Path cases,Path results)throws Exception{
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
            String configHash=WindSimulation.sha256(cfg);
            Properties expected=receipt(configHash,codeHash,terrainHash,maskHash,runtimeHash);
            ProcessBuilder b=new ProcessBuilder(childCommand(java,heap,cfg));
            b.redirectErrorStream(true);b.redirectOutput(out.resolve("run.log").toFile());
            try{
                Files.createDirectories(out);
                // A hard-killed parent can leave its child alive. The child
                // holds this separate lock until it exits, including export.
                // Retain ownership during validation, log archival and receipt
                // staging; release only immediately before starting the child.
                try(FileChannel caseChannel=FileChannel.open(out.resolve(".case.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE)){
                    FileLock caseOwnership=tryLock(caseChannel);
                    if(caseOwnership==null){System.out.println("Already running: a case process owns "+out.toAbsolutePath());return 76;}
                    try(FileLock held=caseOwnership){
                        if(Files.exists(out.resolve("COMPLETED"))) {
                            verifyOrFinalizeCompleted(out,expected);
                            completed++;System.out.printf("Reusing checked completed direction %03d%n",angle);continue;
                        }
                        SolverCheckpoint.Header restart=validateRestart(out,SimulationConfig.load(cfg),terrainHash,maskHash,Boolean.getBoolean("wind.resume"));
                        stageAttempt(out,expected,restart);
                    }
                }
            }catch(Exception failure){writeBatchStatus(results,"failed",angle,completed,only<0?24:1);throw failure;}
            Process child;
            try{child=b.start();}catch(IOException failure){writeBatchStatus(results,"failed",angle,completed,only<0?24:1);throw failure;}
            Thread hook=new Thread(child::destroy,"expanded-case-cleanup"); Runtime.getRuntime().addShutdownHook(hook);
            int status;
            try{status=child.waitFor();}finally{Runtime.getRuntime().removeShutdownHook(hook);}
            if(status==76){
                writeBatchStatus(results,"running",angle,completed,only<0?24:1);
                System.out.printf("Already running: direction %03d is owned by another case process%n",angle);return 76;
            }
            if(status==75&&Files.isRegularFile(out.resolve("PAUSED"))&&!Files.exists(out.resolve("COMPLETED"))){
                writeBatchStatus(results,"paused",angle,completed,only<0?24:1);
                System.out.printf("Paused direction %03d with a checkpoint; resume with the same batch inputs%n",angle);return 75;
            }
            if(status!=0||!Files.exists(out.resolve("COMPLETED"))){writeBatchStatus(results,"failed",angle,completed,only<0?24:1);throw new IOException("Direction "+angle+" did not complete; inspect "+out.resolve("run.log"));}
            // The child's redirected run.log is closed only after waitFor().
            // Adopt only the unchanged child manifest anchored by COMPLETED.
            try{verifyOrFinalizeCompleted(out,expected);}
            catch(Exception failure){writeBatchStatus(results,"failed",angle,completed,only<0?24:1);throw failure;}
            completed++;
            System.out.printf("Completed direction %03d%n",angle);
        }
        if(render){
            writeBatchStatus(results,"rendering",-1,completed,24);
            Process pictures=new ProcessBuilder(java.toString(),"-Xmx1g","-Djava.awt.headless=true","-cp",System.getProperty("java.class.path"),ExpandedAtlasRenderer.class.getName(),results.toString()).inheritIO().start();
            if(pictures.waitFor()!=0){writeBatchStatus(results,"render_failed",-1,completed,24);throw new IOException("Numerical cases completed but atlas rendering failed");}
        }
        writeBatchStatus(results,"completed",-1,completed,only<0?24:1);
        return 0;
    }

    private static java.util.List<String> childCommand(Path java,int heap,Path cfg){
        java.util.List<String> command=new java.util.ArrayList<>();
        command.add(java.toString());command.add("-Xmx"+heap+"m");command.add("-Djava.awt.headless=true");
        for(String argument:ManagementFactory.getRuntimeMXBean().getInputArguments())
            if(argument.equals("-XX:+UseSerialGC")||argument.startsWith("-XX:NewSize=")||argument.startsWith("-XX:MaxNewSize=")||argument.startsWith("-XX:MinHeapFreeRatio=")||argument.startsWith("-XX:MaxHeapFreeRatio="))command.add(argument);
        for(String key:System.getProperties().stringPropertyNames())if(key.startsWith("wind."))command.add("-D"+key+"="+System.getProperty(key));
        command.add("-cp");command.add(System.getProperty("java.class.path"));command.add(WindSimulation.class.getName());command.add(cfg.toString());return command;
    }

    static FileLock tryLock(FileChannel channel)throws IOException{
        try{return channel.tryLock();}catch(OverlappingFileLockException alreadyHeld){return null;}
    }

    static boolean caseLockAvailable(Path directory)throws IOException{
        try(FileChannel channel=FileChannel.open(directory.resolve(".case.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE)){
            FileLock ownership=tryLock(channel);if(ownership==null)return false;
            try(FileLock held=ownership){return true;}
        }
    }

    static Properties receipt(String configHash,String codeHash,String terrainHash,String maskHash,String runtimeHash){
        Properties p=new Properties();String[] values={configHash,codeHash,terrainHash,maskHash,runtimeHash};
        for(int i=0;i<RECEIPT_HASHES.length;i++)p.setProperty(RECEIPT_HASHES[i],values[i]);return p;
    }

    /** Checks the complete checkpoint without allocating a solver. A partial
     * export is resumable only from a valid, physically compatible checkpoint. */
    static SolverCheckpoint.Header validateRestart(Path directory,SimulationConfig c,String terrainHash,String maskHash,boolean resume)throws IOException{
        Path checkpoint=directory.resolve("state.checkpoint");SolverCheckpoint.Header header=null;
        if(resume&&Files.isRegularFile(checkpoint)){
            header=SolverCheckpoint.inspect(checkpoint);
            String expected=SolverCheckpoint.physicalFingerprint(c,terrainHash,maskHash);
            if(!expected.equals(header.fingerprint))throw new IOException("Checkpoint physical configuration or terrain/water-mask fingerprint differs: "+checkpoint);
            if(header.time>c.endTime+1e-9)throw new IOException("Checkpoint time exceeds requested end time: "+checkpoint);
        }
        if(Files.exists(directory.resolve("summary.json"))&&header==null)
            throw new IOException("Incomplete summary.json requires wind.resume=true and a validated state.checkpoint: "+directory);
        return header;
    }

    /** Persist provenance before ProcessBuilder.start; retain the prior attempt
     * before redirectOutput would truncate its log. Completed cases never enter
     * this path. A changed unfinished attempt requires a validated restart. */
    static void stageAttempt(Path directory,Properties expected,SolverCheckpoint.Header restart)throws Exception{
        Path receipt=directory.resolve(RECEIPT),log=directory.resolve("run.log");
        if(Files.isRegularFile(receipt)&&restart==null&&!matchingReceipt(readProperties(receipt),expected))
            throw new IOException("Unfinished result provenance differs and no validated checkpoint is available: "+directory);
        Properties staged=new Properties();staged.putAll(expected);
        staged.setProperty("receipt_format","2");staged.setProperty("attempt_started_utc",java.time.Instant.now().toString());
        staged.setProperty("resumed_from_checkpoint",Boolean.toString(restart!=null));
        if(restart!=null){staged.setProperty("restart_checkpoint_sha256",restart.sha256);staged.setProperty("restart_time_s",Double.toString(restart.time));staged.setProperty("restart_step",Integer.toString(restart.step));}
        String attempt=System.currentTimeMillis()+"-"+UUID.randomUUID().toString().substring(0,8);
        if(Files.isRegularFile(receipt)){
            String name="attempt-"+attempt+"-receipt.properties";
            staged.setProperty("previous_receipt_file",name);staged.setProperty("previous_receipt_sha256",WindSimulation.sha256(receipt));
            Files.move(receipt,directory.resolve(name),StandardCopyOption.ATOMIC_MOVE);
        }
        if(Files.isRegularFile(log)){
            String name="attempt-"+attempt+"-run.log";
            staged.setProperty("previous_run_log_file",name);staged.setProperty("previous_run_log_sha256",WindSimulation.sha256(log));
            Files.move(log,directory.resolve(name),StandardCopyOption.ATOMIC_MOVE);
        }
        StringWriter content=new StringWriter();staged.store(content,"Persisted BEFORE child start; this receipt is not a completion claim");
        atomicText(receipt,content.toString());
    }

    private static void atomicText(Path destination,String text)throws IOException{
        Path temporary=Files.createTempFile(destination.toAbsolutePath().getParent(),destination.getFileName()+".pending-",".tmp");
        boolean moved=false;
        try{
            try(FileChannel channel=FileChannel.open(temporary,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING)){
                ByteBuffer bytes=StandardCharsets.UTF_8.encode(text);while(bytes.hasRemaining())channel.write(bytes);channel.force(true);
            }
            Files.move(temporary,destination,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);moved=true;
        }finally{if(!moved)Files.deleteIfExists(temporary);}
    }

    /** A fully committed manifest is always verified strictly. Recovery is
     * permitted only when COMPLETED identifies the exact unchanged child
     * manifest, and that child anchored all numerical outputs and this receipt. */
    static boolean verifyOrFinalizeCompleted(Path directory,Properties expected)throws Exception{
        requireOutputs(directory);
        Properties saved=readProperties(directory.resolve(RECEIPT));
        if(!matchingReceipt(saved,expected))throw new IOException("Existing result provenance differs; preserve it and choose a new results directory: "+directory);
        Properties done=readProperties(directory.resolve("COMPLETED"));
        verifyCompletionMetadata(directory,expected,done);
        String childHash=done.getProperty("child_manifest_sha256");
        if(childHash!=null&&!validHash(childHash))throw new IOException("Invalid child_manifest_sha256 in COMPLETED: "+directory);
        Path manifest=directory.resolve(MANIFEST);
        if(childHash!=null&&Files.isRegularFile(manifest)&&WindSimulation.sha256(manifest).equalsIgnoreCase(childHash)){
            verifyNumericalManifest(directory,done);
            Map<String,String> child=readChecksums(manifest);
            if(child.containsKey("COMPLETED"))throw new IOException("Anchored child manifest unexpectedly contains COMPLETED: "+manifest);
            for(String name:NUMERICAL_OUTPUTS)requireChecksumEntry(child,name,manifest);
            requireChecksumEntry(child,RECEIPT,manifest);requireChecksumEntry(child,NUMERICAL_MANIFEST,manifest);
            requireChecksumEntry(child,"run.log",manifest);
            // Only stdout changes after WindSimulation writes its child hash.
            // Every other entry must still match; no hashes are regenerated to
            // make a modified numerical field appear valid.
            verifyChecksums(directory,child,"run.log");
            refreshOutputManifest(directory);
            return true;
        }
        // A missing/altered child manifest cannot fall back to blind rehashing.
        // This also preserves strict verification of all legacy final manifests.
        verifyOutputManifest(directory);
        if("2".equals(saved.getProperty("receipt_format"))||done.getProperty("numerical_manifest_sha256")!=null)
            verifyNumericalManifest(directory,done);
        return false;
    }

    private static void verifyNumericalManifest(Path directory,Properties done)throws Exception{
        Path manifest=directory.resolve(NUMERICAL_MANIFEST);String expected=done.getProperty("numerical_manifest_sha256");
        if(!validHash(expected)||!Files.isRegularFile(manifest)||!WindSimulation.sha256(manifest).equalsIgnoreCase(expected))
            throw new IOException("NUMERICAL_SHA256SUMS.txt is missing or differs from COMPLETED: "+directory);
        Map<String,String> checksums=readChecksums(manifest);
        for(String name:NUMERICAL_OUTPUTS)requireChecksumEntry(checksums,name,manifest);
        requireChecksumEntry(checksums,RECEIPT,manifest);
        verifyChecksums(directory,checksums,null);
    }

    private static void verifyCompletionMetadata(Path directory,Properties expected,Properties done)throws Exception{
        Properties c=readProperties(directory.resolve("case.properties")),m=readProperties(directory.resolve("metadata.properties"));
        if(!WindSimulation.sha256(directory.resolve("case.properties")).equals(expected.getProperty("config_sha256")))
            throw new IOException("Completed case.properties differs from the requested config fingerprint: "+directory);
        String name=c.getProperty("case_name");
        if(name==null||!name.equals(done.getProperty("case"))||!name.equals(m.getProperty("case_name")))
            throw new IOException("COMPLETED/metadata case name disagrees with case.properties: "+directory);
        if("diagnostic_probe".equals(m.getProperty("execution_kind")))throw new IOException("Diagnostic probe cannot be accepted as a completed batch case: "+directory);
        String summary=Files.readString(directory.resolve("summary.json"),StandardCharsets.UTF_8);
        double time=propertyNumber(c,"end_time_s");
        same(time,propertyNumber(done,"time_s"),"COMPLETED time_s");same(time,propertyNumber(m,"time_s"),"metadata time_s");
        same(time,jsonNumber(summary,"time_s"),"summary time_s");
        int steps=propertyInteger(m,"steps");if(steps<0)throw new IOException("Negative completed step count");
        same(steps,jsonNumber(summary,"steps"),"summary steps");
        for(String dimension:new String[]{"nx","ny","nz"})same(propertyInteger(c,dimension),propertyInteger(m,dimension),"metadata "+dimension);
        Matcher grid=Pattern.compile("\\\"grid\\\"\\s*:\\s*\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\]").matcher(summary);
        if(!grid.find()||Integer.parseInt(grid.group(1))!=propertyInteger(c,"nx")||Integer.parseInt(grid.group(2))!=propertyInteger(c,"ny")||Integer.parseInt(grid.group(3))!=propertyInteger(c,"nz"))
            throw new IOException("summary grid disagrees with case.properties");
        same(propertyNumber(c,"wind_from_deg"),propertyNumber(m,"wind_from_deg"),"metadata wind_from_deg");
        same(propertyNumber(c,"wind_from_deg"),jsonNumber(summary,"wind_from_deg"),"summary wind_from_deg");
        if(!expected.getProperty("terrain_sha256").equals(m.getProperty("terrain_sha256"))||!expected.getProperty("water_mask_sha256").equals(m.getProperty("water_mask_sha256")))
            throw new IOException("Completed terrain/water-mask metadata disagrees with parent receipt");
        double residual=jsonNumber(summary,"pressure_relative_residual"),tolerance=propertyNumber(c,"pressure_relative_tolerance");
        if(residual<0||residual>tolerance*1.05)throw new IOException("Completed pressure residual exceeds requested tolerance");
    }

    private static boolean matchingReceipt(Properties saved,Properties expected){
        for(String key:RECEIPT_HASHES)if(expected.getProperty(key)==null||!expected.getProperty(key).equals(saved.getProperty(key)))return false;
        return true;
    }
    private static Properties readProperties(Path path)throws IOException{
        Properties p=new Properties();try(Reader reader=Files.newBufferedReader(path,StandardCharsets.UTF_8)){p.load(reader);}return p;
    }
    private static boolean validHash(String hash){return hash!=null&&hash.matches("[0-9a-fA-F]{64}");}
    private static double propertyNumber(Properties p,String key)throws IOException{
        try{double value=Double.parseDouble(p.getProperty(key));if(!Double.isFinite(value))throw new NumberFormatException();return value;}
        catch(RuntimeException invalid){throw new IOException("Missing or invalid "+key,invalid);}
    }
    private static int propertyInteger(Properties p,String key)throws IOException{
        double value=propertyNumber(p,key);if(value!=(int)value)throw new IOException("Expected integer "+key);return (int)value;
    }
    private static double jsonNumber(String text,String key)throws IOException{
        Matcher match=Pattern.compile("\\\""+Pattern.quote(key)+"\\\"\\s*:\\s*([-+0-9.eE]+)").matcher(text);
        if(!match.find())throw new IOException("Missing summary "+key);
        try{double value=Double.parseDouble(match.group(1));if(!Double.isFinite(value))throw new NumberFormatException();return value;}
        catch(NumberFormatException invalid){throw new IOException("Invalid summary "+key,invalid);}
    }
    private static void same(double expected,double actual,String label)throws IOException{
        if(Math.abs(expected-actual)>1e-7)throw new IOException("Disagreeing "+label+": expected "+expected+", got "+actual);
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
                    .filter(p -> !p.getFileName().toString().equals(".case.lock"))
                    .filter(p -> !p.getFileName().toString().startsWith("state.checkpoint"))
                    .filter(p -> !p.getFileName().toString().endsWith(".tmp")&&!p.getFileName().toString().endsWith(".request"))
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
        Map<String,String> expected=readChecksums(manifest);
        verifyChecksums(directory,expected,null);
        for (String name : REQUIRED_OUTPUTS)requireChecksumEntry(expected,name,manifest);
    }

    private static Map<String,String> readChecksums(Path manifest)throws IOException{
        if (!Files.isRegularFile(manifest) || Files.size(manifest) == 0) {
            throw new IOException("Missing or empty output manifest: " + manifest);
        }
        Map<String, String> expected = new HashMap<>();
        for (String line : Files.readAllLines(manifest, StandardCharsets.UTF_8)) {
            String[] parts = line.split("  ", 2);
            if (parts.length != 2 || !parts[0].matches("[0-9a-fA-F]{64}")
                    || parts[1].isEmpty() || parts[1].contains("/") || parts[1].contains("\\")
                    || parts[1].equals(".") || parts[1].equals("..")
                    || parts[1].equals(manifest.getFileName().toString()) || parts[1].equals(MANIFEST + ".tmp")
                    || expected.put(parts[1], parts[0]) != null) {
                throw new IOException("Malformed or duplicate output checksum in " + manifest);
            }
        }
        return expected;
    }

    private static void verifyChecksums(Path directory,Map<String,String> expected,String ignoredName)throws Exception{
        for(Map.Entry<String,String> entry:expected.entrySet()){
            if(entry.getKey().equals(ignoredName))continue;
            Path file=directory.resolve(entry.getKey());
            if (!Files.isRegularFile(file)) throw new IOException("Missing checksummed output: " + file);
            if (!WindSimulation.sha256(file).equalsIgnoreCase(entry.getValue())) {
                throw new IOException("Output SHA-256 mismatch: " + file);
            }
        }
    }

    private static void requireChecksumEntry(Map<String,String> expected,String name,Path manifest)throws IOException{
        if(!expected.containsKey(name))throw new IOException("Required output is absent from checksum manifest "+manifest+": "+name);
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
