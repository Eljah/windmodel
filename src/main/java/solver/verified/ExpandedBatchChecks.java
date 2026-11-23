package solver.verified;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Small checksum regression fixtures; no wind simulation is executed. */
public final class ExpandedBatchChecks {
    private ExpandedBatchChecks() { }

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("wind-expanded-manifest-check-");
        try {
            for (String name : new String[]{
                    "case.properties", "metadata.properties", "diagnostics.csv", "summary.json",
                    "terrain.csv", "slice.csv", "section.csv", "mast-water.csv", "mast-summary.json",
                    "run.log", "COMPLETED", "expanded-batch.properties"}) {
                Files.writeString(directory.resolve(name), "checksum verification fixture\n", StandardCharsets.UTF_8);
            }
            ExpandedMastBatch.refreshOutputManifest(directory);
            ExpandedMastBatch.verifyOutputManifest(directory);

            // Reproduce the former race: the child's last stdout message arrived after hashing.
            Files.writeString(directory.resolve("run.log"), "Completed: fixture\n",
                    StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            expectFailure(directory, "run.log");
            ExpandedMastBatch.refreshOutputManifest(directory);
            ExpandedMastBatch.verifyOutputManifest(directory);

            // Resume must refuse a changed numeric output even when inputs and COMPLETED remain.
            Path field = directory.resolve("mast-water.csv");
            String original = Files.readString(field);
            Files.writeString(field, "changed field bytes\n", StandardCharsets.UTF_8);
            expectFailure(directory, "mast-water.csv");
            Files.writeString(field, original, StandardCharsets.UTF_8);
            ExpandedMastBatch.verifyOutputManifest(directory);

            // Losing an output cannot be hidden by a still-present completion marker.
            Files.delete(directory.resolve("summary.json"));
            expectFailure(directory, "summary.json");
            System.out.println("ALL EXPANDED BATCH CHECKS PASSED (closed log, changed field, missing output)");
        } finally {
            try (Stream<Path> files = Files.walk(directory)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) Files.delete(file);
            }
        }
    }

    private static void expectFailure(Path directory, String filename) throws Exception {
        try {
            ExpandedMastBatch.verifyOutputManifest(directory);
        } catch (IOException expected) {
            if (expected.getMessage().contains(filename)) return;
            throw new AssertionError("Expected a checksum failure naming " + filename, expected);
        }
        throw new AssertionError("Changed or missing output was accepted: " + filename);
    }
}
