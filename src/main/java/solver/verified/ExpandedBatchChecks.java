package solver.verified;

import java.io.IOException;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.Properties;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Small recovery/checksum/ownership fixtures. No projection or CFD step runs. */
public final class ExpandedBatchChecks {
    private static final String TERRAIN=repeat('a'),MASK=repeat('b'),CODE=repeat('c'),RUNTIME=repeat('d');
    private static final String[] NUMERICAL={"case.properties","metadata.properties","diagnostics.csv","summary.json",
        "terrain.csv","slice.csv","section.csv","mast-water.csv","mast-summary.json","expanded-batch.properties"};
    private static int passed;
    private ExpandedBatchChecks() { }

    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("wind-expanded-recovery-check-");
        try{
            ownership(root.resolve("locks"));
            checkpointRestart(root.resolve("restart"));

            Fixture complete=new Fixture(root.resolve("parent-crash"),1800);
            complete.sealChild();
            require(ExpandedMastBatch.verifyOrFinalizeCompleted(complete.dir,complete.expected),"Unfinalized child was not recovered");
            require(!ExpandedMastBatch.verifyOrFinalizeCompleted(complete.dir,complete.expected),"Final result should be verified without re-finalization");
            String finalManifest=Files.readString(complete.dir.resolve("SHA256SUMS.txt"));
            require(finalManifest.contains("  COMPLETED\n")&&finalManifest.contains("  NUMERICAL_SHA256SUMS.txt\n"),"Final manifest lacks completion evidence");
            require(!finalManifest.contains(".case.lock")&&!finalManifest.contains("state.checkpoint"),"Mutable ownership/restart files entered final manifest");
            require(!finalManifest.contains("COMPLETED.tmp")&&!finalManifest.contains("pause.request"),"Temporary/control files entered final manifest");
            pass("parent_crash_after_child_completion: anchored numerical files + late stdout finalized once");

            Properties otherCode=new Properties();otherCode.putAll(complete.expected);otherCode.setProperty("code_sha256",repeat('e'));
            expect(() -> ExpandedMastBatch.verifyOrFinalizeCompleted(complete.dir,otherCode),"provenance");
            pass("completed_code_fingerprint_remains_strict");

            String originalLog=Files.readString(complete.dir.resolve("run.log"));
            Files.writeString(complete.dir.resolve("run.log"),"unexpected late mutation\n",StandardCharsets.UTF_8,StandardOpenOption.APPEND);
            expectUnchangedManifest(complete,"run.log");
            Files.writeString(complete.dir.resolve("run.log"),originalLog,StandardCharsets.UTF_8);
            pass("committed_log_corruption_is_not_rehashed");

            Files.writeString(complete.dir.resolve("SHA256SUMS.txt"),finalManifest.replaceAll("(?m)^[0-9a-fA-F]{64}  COMPLETED\\R",""),StandardCharsets.UTF_8);
            expectUnchangedManifest(complete,"COMPLETED");
            Files.writeString(complete.dir.resolve("SHA256SUMS.txt"),finalManifest,StandardCharsets.UTF_8);
            pass("damaged_final_manifest_cannot_fall_back_to_child_recovery");

            Fixture corruptField=new Fixture(root.resolve("changed-child-field"),1800);corruptField.sealChild();
            Files.writeString(corruptField.dir.resolve("mast-water.csv"),"changed field bytes\n",StandardCharsets.UTF_8);
            expectUnchangedManifest(corruptField,"mast-water.csv");pass("corrupt_child_field_is_not_adopted");

            Fixture corruptNumerical=new Fixture(root.resolve("changed-numerical-manifest"),1800);corruptNumerical.sealChild();
            Files.writeString(corruptNumerical.dir.resolve("NUMERICAL_SHA256SUMS.txt"),"\n",StandardCharsets.UTF_8,StandardOpenOption.APPEND);
            expectUnchangedManifest(corruptNumerical,"NUMERICAL_SHA256SUMS.txt");pass("numerical_manifest_anchor_enforced");

            Fixture corruptChild=new Fixture(root.resolve("changed-child-manifest"),1800);corruptChild.sealChild();
            Files.writeString(corruptChild.dir.resolve("SHA256SUMS.txt"),"\n",StandardCharsets.UTF_8,StandardOpenOption.APPEND);
            expectUnchangedManifest(corruptChild,"SHA256SUMS.txt");pass("child_manifest_anchor_enforced");

            Fixture wrongTime=new Fixture(root.resolve("inconsistent-final-time"),1799);wrongTime.sealChild();
            expectUnchangedManifest(wrongTime,"summary time_s");pass("completed_time_must_equal_requested_time");

            Files.delete(complete.dir.resolve("summary.json"));
            expectUnchangedManifest(complete,"summary.json");pass("missing_completed_output_is_not_adopted");
            System.out.printf("ALL EXPANDED BATCH CHECKS PASSED (%d recovery/integrity/ownership checks; no CFD steps)%n",passed);
        }finally{
            try(Stream<Path> paths=Files.walk(root)){
                for(Path file:paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList()))Files.delete(file);
            }
        }
    }

    private static void ownership(Path dir)throws Exception{
        Files.createDirectories(dir);Path rootLock=dir.resolve(".batch.lock");
        try(FileChannel first=FileChannel.open(rootLock,StandardOpenOption.CREATE,StandardOpenOption.WRITE);
                FileChannel second=FileChannel.open(rootLock,StandardOpenOption.WRITE)){
            FileLock held=ExpandedMastBatch.tryLock(first);require(held!=null,"First process lock was not acquired");
            require(ExpandedMastBatch.tryLock(second)==null,"Duplicate batch acquired an occupied lock");held.release();
            try(FileLock next=ExpandedMastBatch.tryLock(second)){require(next!=null,"OS lock was not reusable after release");}
        }
        require(Files.exists(rootLock),"Lock file should remain while ownership is released");
        Path caseLock=dir.resolve(".case.lock");
        try(FileChannel child=FileChannel.open(caseLock,StandardOpenOption.CREATE,StandardOpenOption.WRITE);FileLock held=child.lock()){
            require(!ExpandedMastBatch.caseLockAvailable(dir),"Orphan-child ownership was ignored");
        }
        require(ExpandedMastBatch.caseLockAvailable(dir),"Released child lock is still reported busy");
        pass("OS_locks_prevent_duplicate_batch_and_orphan_child_overlap");
    }

    private static void checkpointRestart(Path dir)throws Exception{
        Files.createDirectories(dir);SimulationConfig c=new SimulationConfig();
        c.nx=4;c.ny=4;c.nz=4;c.lengthX=100;c.lengthY=100;c.zMin=0;c.zMax=100;c.sliceAgl=1;c.endTime=1800;
        MacSolver s=new MacSolver(c,Terrain.flat(-50,50,-50,50,-1));
        // Synthetic serialization fixture only; no solver initialization or step.
        s.time=.25;s.step=3;s.lastDt=.1;s.lastCfl=.3;s.lastPressureResidual=1e-8;
        Path checkpoint=dir.resolve("state.checkpoint");SolverCheckpoint.save(checkpoint,s,TERRAIN,MASK);
        Files.writeString(dir.resolve("summary.json"),"{\"incomplete_export_fixture\":true}\n",StandardCharsets.UTF_8);
        String incomplete=Files.readString(dir.resolve("summary.json"));
        SolverCheckpoint.Header restart=ExpandedMastBatch.validateRestart(dir,c,TERRAIN,MASK,true);
        require(restart!=null&&restart.step==3&&restart.time==.25,"Validated partial export did not select its checkpoint");
        require(Files.readString(dir.resolve("summary.json")).equals(incomplete),"Restart validation deleted or rewrote a partial export");
        expect(()->ExpandedMastBatch.validateRestart(dir,c,TERRAIN,MASK,false),"summary.json");
        c.windFromDegrees=225;expect(()->ExpandedMastBatch.validateRestart(dir,c,TERRAIN,MASK,true),"fingerprint");c.windFromDegrees=135;
        expect(()->ExpandedMastBatch.validateRestart(dir,c,repeat('f'),MASK,true),"fingerprint");
        pass("partial_export_requires_enabled_valid_physical_checkpoint");

        Properties expected=ExpandedMastBatch.receipt(repeat('1'),CODE,TERRAIN,MASK,RUNTIME);
        ExpandedMastBatch.stageAttempt(dir,expected,restart);
        require(Files.isRegularFile(dir.resolve("expanded-batch.properties")),"Receipt was not persisted before child start");
        String priorReceipt=Files.readString(dir.resolve("expanded-batch.properties"));
        Files.writeString(dir.resolve("run.log"),"previous attempt log\n",StandardCharsets.UTF_8);
        Properties next=new Properties();next.putAll(expected);next.setProperty("code_sha256",repeat('e'));
        ExpandedMastBatch.stageAttempt(dir,next,restart);
        Properties current=readProperties(dir.resolve("expanded-batch.properties"));
        Path archivedReceipt=dir.resolve(current.getProperty("previous_receipt_file")),archivedLog=dir.resolve(current.getProperty("previous_run_log_file"));
        require(Files.readString(archivedReceipt).equals(priorReceipt),"Previous receipt was not retained");
        require(Files.readString(archivedLog).equals("previous attempt log\n"),"Previous run log was truncated");
        require(WindSimulation.sha256(archivedReceipt).equals(current.getProperty("previous_receipt_sha256")),"Archived receipt checksum mismatch");
        require(WindSimulation.sha256(archivedLog).equals(current.getProperty("previous_run_log_sha256")),"Archived log checksum mismatch");
        require(current.getProperty("restart_checkpoint_sha256").equals(restart.sha256),"Starting checkpoint is not recorded");
        require(Files.readString(dir.resolve("summary.json")).equals(incomplete),"Attempt staging changed a partial result");
        pass("prestart_receipt_and_previous_attempt_history_survive_restart");

        try(FileChannel channel=FileChannel.open(checkpoint,StandardOpenOption.READ,StandardOpenOption.WRITE)){
            ByteBuffer one=ByteBuffer.allocate(1);channel.read(one,512);one.flip();byte value=one.get();one.clear();one.put((byte)(value^1));one.flip();channel.write(one,512);
        }
        expect(()->ExpandedMastBatch.validateRestart(dir,c,TERRAIN,MASK,true),"SHA-256");
        Files.delete(checkpoint);expect(()->ExpandedMastBatch.validateRestart(dir,c,TERRAIN,MASK,true),"state.checkpoint");
        pass("corrupt_or_missing_restart_refused_without_modifying_partial_export");
    }

    private static final class Fixture{
        final Path dir;final Properties expected;
        Fixture(Path dir,double summaryTime)throws Exception{
            this.dir=dir;Files.createDirectories(dir);
            String config="case_name=recovery-fixture\nnx=4\nny=4\nnz=4\nend_time_s=1800.0\nwind_from_deg=135.0\npressure_relative_tolerance=1e-7\n";
            Files.writeString(dir.resolve("case.properties"),config,StandardCharsets.UTF_8);
            expected=ExpandedMastBatch.receipt(WindSimulation.sha256(dir.resolve("case.properties")),CODE,TERRAIN,MASK,RUNTIME);
            ExpandedMastBatch.stageAttempt(dir,expected,null);
            String metadata="case_name=recovery-fixture\nnx=4\nny=4\nnz=4\ntime_s=1800.0\nsteps=10\nwind_from_deg=135.0\nterrain_sha256="+TERRAIN+"\nwater_mask_sha256="+MASK+"\n";
            Files.writeString(dir.resolve("metadata.properties"),metadata,StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("summary.json"),"{\"time_s\":"+summaryTime+",\"steps\":10,\"grid\":[4,4,4],\"wind_from_deg\":135.0,\"pressure_relative_residual\":1e-8}\n",StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("diagnostics.csv"),"step,time_s\n10,1800.0\n",StandardCharsets.UTF_8);
            for(String name:new String[]{"terrain.csv","slice.csv","section.csv","mast-water.csv","mast-summary.json"})
                Files.writeString(dir.resolve(name),"Synthetic checksum fixture, not a wind result: "+name+"\n",StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("run.log"),"Before final stdout\n",StandardCharsets.UTF_8);
            Files.writeString(dir.resolve(".case.lock"),"",StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("state.checkpoint.partial-test.tmp"),"interrupted temporary restart file\n",StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("COMPLETED.tmp"),"interrupted marker fixture\n",StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("pause.request"),"control request fixture\n",StandardCharsets.UTF_8);
        }
        void sealChild()throws Exception{
            StringBuilder numerical=new StringBuilder();
            for(String name:NUMERICAL)numerical.append(WindSimulation.sha256(dir.resolve(name))).append("  ").append(name).append('\n');
            Files.writeString(dir.resolve("NUMERICAL_SHA256SUMS.txt"),numerical.toString(),StandardCharsets.UTF_8);
            StringBuilder child=new StringBuilder();
            try(Stream<Path> files=Files.list(dir)){
                for(Path file:files.filter(Files::isRegularFile).filter(p->!p.getFileName().toString().equals(".case.lock")&&!p.getFileName().toString().startsWith("state.checkpoint")&&!p.getFileName().toString().endsWith(".tmp")&&!p.getFileName().toString().endsWith(".request")).sorted().collect(Collectors.toList()))
                    child.append(WindSimulation.sha256(file)).append("  ").append(file.getFileName()).append('\n');
            }
            Files.writeString(dir.resolve("SHA256SUMS.txt"),child.toString(),StandardCharsets.UTF_8);
            String done="case=recovery-fixture\ntime_s=1800.0\nnumerical_manifest_sha256="+WindSimulation.sha256(dir.resolve("NUMERICAL_SHA256SUMS.txt"))+"\nchild_manifest_sha256="+WindSimulation.sha256(dir.resolve("SHA256SUMS.txt"))+"\n";
            Files.writeString(dir.resolve("COMPLETED"),done,StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("run.log"),"Completed: fixture\n",StandardCharsets.UTF_8,StandardOpenOption.APPEND);
        }
    }

    private static void expectUnchangedManifest(Fixture fixture,String text)throws Exception{
        String before=Files.readString(fixture.dir.resolve("SHA256SUMS.txt"));
        expect(()->ExpandedMastBatch.verifyOrFinalizeCompleted(fixture.dir,fixture.expected),text);
        require(before.equals(Files.readString(fixture.dir.resolve("SHA256SUMS.txt"))),"Failure silently rewrote checksum manifest");
    }
    @FunctionalInterface private interface Operation{void run()throws Exception;}
    private static void expect(Operation operation,String text)throws Exception{
        try{operation.run();}catch(IOException expected){if(expected.getMessage().contains(text))return;throw new AssertionError("Expected failure containing "+text,expected);}
        throw new AssertionError("Invalid state was accepted; expected "+text);
    }
    private static Properties readProperties(Path path)throws IOException{
        Properties p=new Properties();try(Reader reader=Files.newBufferedReader(path,StandardCharsets.UTF_8)){p.load(reader);}return p;
    }
    private static String repeat(char c){StringBuilder value=new StringBuilder(64);for(int i=0;i<64;i++)value.append(c);return value.toString();}
    private static void require(boolean test,String message){if(!test)throw new AssertionError(message);}
    private static void pass(String name){passed++;System.out.println("PASS "+name);}
}

