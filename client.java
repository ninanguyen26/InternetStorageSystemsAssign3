/**
 * CIS4930 Internet Storage Systems - Programming Assignment #3
 * Client: connects to the server, generates a random file ordering, and runs
 *         one round-trip measurement per SEND command for batch sizes 1, 2, 3.
 *         Statistics (min, mean, max, std-dev) are accumulated per batch size
 *         and printed once at least 5 successful attempts are collected.
 *         The user can also type "bye" to disconnect.
 *
 * to compile: javac server.java client.java
 * to run:     java client [serverURL] [port_number]
 */

import java.net.*;
import java.io.*;
import java.util.Arrays;
import java.util.Random;
import java.util.UUID;

public class client {

    // Local folder where received files are saved.
    // Use a per-process subdirectory to avoid file-lock collisions across clients.
    private static final String SAVE_DIRECTORY       = buildSaveDirectory();

    // Total number of BMP files available on the server (PA#2 5 + 5 new).
    private static final int    TOTAL_FILES           = 10;

    // Number of round-trip measurements per batch-size experiment.
    private static final int    MEASUREMENTS_PER_RUN  = 5;

    // Valid batch sizes required by the assignment spec.
    private static final int    MIN_BATCH_SIZE         = 1;
    private static final int    MAX_BATCH_SIZE         = 3;

    // Network / IO handles.
    private Socket           socket;
    private DataInputStream  dataIn;
    private DataOutputStream dataOut;
    private BufferedReader   userInput;

    // Running statistics per batch size (index 1..3 used).
    private final int[]    successfulCounts = new int[MAX_BATCH_SIZE + 1];
    private final int[]    totalAttempts    = new int[MAX_BATCH_SIZE + 1];
    private final double[] minRTTByBatch    = new double[MAX_BATCH_SIZE + 1];
    private final double[] maxRTTByBatch    = new double[MAX_BATCH_SIZE + 1];
    private final double[] sumRTTByBatch    = new double[MAX_BATCH_SIZE + 1];
    private final double[] sumSqRTTByBatch  = new double[MAX_BATCH_SIZE + 1];

    private static String buildSaveDirectory() {
        return "./received_files/client_" + UUID.randomUUID().toString() + "/";
    }

    // Constructor – drives the entire client session.
    public client(String serverURL, int port) {
        try {
            // Create the local save directory if it does not exist.
            File saveDir = new File(SAVE_DIRECTORY);
            if (!saveDir.exists()) {
                saveDir.mkdirs();
                System.out.println("Created local save directory: "
                        + saveDir.getAbsolutePath());
            }

            // Establish connection.
            System.out.println("Connecting to " + serverURL + ":" + port + " ...");
            socket    = new Socket(serverURL, port);
            dataIn    = new DataInputStream(socket.getInputStream());
            dataOut   = new DataOutputStream(socket.getOutputStream());
            userInput = new BufferedReader(new InputStreamReader(System.in));
            System.out.println("Connected.\n");

            // Receive and display the greeting.
            String hello = dataIn.readUTF();
            System.out.println("Server: " + hello + "\n");

            for (int b = MIN_BATCH_SIZE; b <= MAX_BATCH_SIZE; b++) {
                minRTTByBatch[b] = Double.MAX_VALUE;
                maxRTTByBatch[b] = Double.NEGATIVE_INFINITY;
            }

            // Generate a random ordering of all 10 file names (Fisher-Yates).
            String[] randomOrder = generateRandomOrder();
            System.out.println("Random file order: " + Arrays.toString(randomOrder));
            System.out.println();

            // Interactive command loop.
            printHelp();
            while (true) {
                System.out.print("Enter command ('SEND' or 'bye'): ");
                String line = userInput.readLine();
                if (line == null) line = "bye";
                line = line.trim();

                if (line.equalsIgnoreCase("bye")) {
                    // Graceful termination.
                    dataOut.writeUTF("bye");
                    dataOut.flush();
                    String response = dataIn.readUTF();
                    System.out.println("Server: " + response);
                    System.out.println("exit");
                    break;

                } else if (line.equalsIgnoreCase("SEND")) {
                    // Batch size is entered on a separate prompt.
                    int batchSize = promptBatchSize();
                    if (batchSize < 1) {
                        System.out.println("Invalid batch size. Please enter 1, 2, or 3.\n");
                        continue;
                    }
                    // Run exactly one timed attempt for this batch size.
                    runSingleAttempt(batchSize, randomOrder);

                } else {
                    System.out.println("Unknown command: " + line);
                    printHelp();
                }
            }

            closeAll();

        } catch (IOException e) {
            System.out.println("Client error: " + e.getMessage());
        }
    }

    /** Prints a short usage hint. */
    private void printHelp() {
        System.out.println("Commands:");
        System.out.println("  SEND  – transfer all 10 BMPs (you will be prompted for batch size)");
        System.out.println("  bye   – disconnect from server\n");
    }

    /**
     * Prompts the user to enter a batch size (1, 2, or 3) on a separate line.
     * Returns -1 if the value is missing or out of range.
     */
    private int promptBatchSize() throws IOException {
        System.out.print("Enter batch size (1, 2, or 3): ");
        String line = userInput.readLine();
        if (line == null) return -1;
        try {
            int n = Integer.parseInt(line.trim());
            return (n >= MIN_BATCH_SIZE && n <= MAX_BATCH_SIZE) ? n : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Implements a random number generator that produces a random sequence of
     * integers 1–10 (Fisher-Yates shuffle), then maps each number to its
     * corresponding BMP file name (e.g. 7 → "sample07.bmp").
     * Each client gets a different ordering on every run.
     */
    private String[] generateRandomOrder() {
        // Step 1: build an integer sequence 1–10.
        int[] sequence = new int[TOTAL_FILES];
        for (int i = 0; i < TOTAL_FILES; i++) sequence[i] = i + 1;

        // Step 2: shuffle the sequence (Fisher-Yates).
        Random rand = new Random();
        for (int i = sequence.length - 1; i > 0; i--) {
            int j    = rand.nextInt(i + 1);
            int tmp  = sequence[i];
            sequence[i] = sequence[j];
            sequence[j] = tmp;
        }

        // Step 3: convert each number to a file name.
        String[] order = new String[TOTAL_FILES];
        for (int i = 0; i < TOTAL_FILES; i++) {
            order[i] = String.format("sample%02d.bmp", sequence[i]);
        }
        return order;
    }

    /**
     * Runs one timed attempt for the given batchSize and updates cumulative
     * statistics for that batch size. Statistics are printed once at least
     * MEASUREMENTS_PER_RUN successful attempts are available.
     *
     * Each attempt transfers ALL 10 BMP files from the server:
     *   - Files are sent in groups of batchSize (last group may be smaller).
     *   - The timer covers the entire 10-file transfer, not a single group.
     *   - Example with batchSize=3: groups are [3 files, 3 files, 3 files, 1 file].
     *
     * @param batchSize   number of files per individual SEND request (1-3)
     * @param randomOrder shuffled array of all 10 file names
     */
    private void runSingleAttempt(int batchSize, String[] randomOrder) throws IOException {
        int numGroups = (int) Math.ceil((double) TOTAL_FILES / batchSize);
        totalAttempts[batchSize]++;
        int attemptNumber = totalAttempts[batchSize];

        System.out.println("\n========================================");
        System.out.printf(" Experiment: batch size = %d%n", batchSize);
        System.out.printf(" %d files per SEND, %d SEND(s) per attempt%n",
                batchSize, numGroups);
        System.out.printf(" Attempt #%d for this batch size%n", attemptNumber);
        System.out.println("========================================");

        System.out.printf("%nAttempt %d - transferring all %d files in groups of %d...%n",
                attemptNumber, TOTAL_FILES, batchSize);

        // ---- start RTT timer (covers the full 10-file transfer) ----
        long startNano = System.nanoTime();

        boolean attemptOk = true;
        int fileIdx = 0; // index into randomOrder for this attempt

        // Loop until all 10 files have been requested.
        while (fileIdx < TOTAL_FILES) {
            // Build next group (may be smaller than batchSize for the last group).
            int groupSize = Math.min(batchSize, TOTAL_FILES - fileIdx);
            String[] groupFiles = new String[groupSize];
            for (int i = 0; i < groupSize; i++) {
                groupFiles[i] = randomOrder[fileIdx++];
            }

            System.out.printf("  Requesting group %s%n", Arrays.toString(groupFiles));

            // Send "SEND" + groupSize + file names for this group.
            dataOut.writeUTF("SEND");
            dataOut.writeInt(groupSize);
            for (String fname : groupFiles) {
                dataOut.writeUTF(fname);
            }
            dataOut.flush();

            // Receive every file in this group.
            for (int i = 0; i < groupSize; i++) {
                String status = dataIn.readUTF();

                if (status.equals("FILE_FOUND")) {
                    String receivedName = dataIn.readUTF();
                    if (!receiveFile(receivedName)) {
                        attemptOk = false;
                    }
                } else if (status.equals("FILE_ERROR")) {
                    String errMsg = dataIn.readUTF();
                    System.out.println("  Error from server: " + errMsg);
                    attemptOk = false;
                } else {
                    System.out.println("  Unexpected server response: " + status);
                    attemptOk = false;
                }
            }
        } // end while (all 10 files sent)

        // ---- stop RTT timer ----
        long endNano = System.nanoTime();
        double rttMs = (endNano - startNano) / 1_000_000.0;

        System.out.printf("  RTT (all %d files): %.3f ms%n", TOTAL_FILES, rttMs);

        if (attemptOk) {
            successfulCounts[batchSize]++;
            sumRTTByBatch[batchSize] += rttMs;
            sumSqRTTByBatch[batchSize] += rttMs * rttMs;
            if (rttMs < minRTTByBatch[batchSize]) minRTTByBatch[batchSize] = rttMs;
            if (rttMs > maxRTTByBatch[batchSize]) maxRTTByBatch[batchSize] = rttMs;
        } else {
            System.out.println("  Attempt had errors - excluded from statistics.");
        }

        int successCount = successfulCounts[batchSize];
        if (successCount >= MEASUREMENTS_PER_RUN) {
            printStatistics(successCount, batchSize,
                    minRTTByBatch[batchSize], maxRTTByBatch[batchSize],
                    sumRTTByBatch[batchSize], sumSqRTTByBatch[batchSize]);
        } else {
            int remaining = MEASUREMENTS_PER_RUN - successCount;
            System.out.printf("Need %d more successful attempt(s) for batch size %d to print stats.%n%n",
                    remaining, batchSize);
        }
    }

    /**
     * Reads one file from the server and saves it to SAVE_DIRECTORY.
     * Called after "FILE_FOUND" + fileName have already been read.
     * Remaining wire format: long fileSize, then fileSize raw bytes.
     *
     * @param fileName name to save the file under locally
     * @return true if received and saved without error
     */
    private boolean receiveFile(String fileName) {
        FileOutputStream fos = null;
        boolean writeOk = true;
        try {
            long fileSize = dataIn.readLong();
            System.out.printf("  Receiving '%s' (%d bytes)...%n", fileName, fileSize);

            File outFile = new File(SAVE_DIRECTORY + fileName);
            try {
                fos = new FileOutputStream(outFile);
            } catch (IOException e) {
                // Keep reading network bytes so protocol stays aligned.
                writeOk = false;
                System.out.println("  Could not open local file '" + fileName + "' for writing: "
                        + e.getMessage());
            }

            byte[] buffer    = new byte[4096];
            long   remaining = fileSize;
            while (remaining > 0) {
                int toRead    = (int) Math.min(buffer.length, remaining);
                int bytesRead = dataIn.read(buffer, 0, toRead);
                if (bytesRead == -1) {
                    throw new IOException("Stream ended before all bytes were received.");
                }

                if (writeOk && fos != null) {
                    try {
                        fos.write(buffer, 0, bytesRead);
                    } catch (IOException e) {
                        // Continue draining incoming bytes to avoid stream corruption.
                        writeOk = false;
                        System.out.println("  Local write failed for '" + fileName + "': "
                                + e.getMessage());
                        try { fos.close(); } catch (IOException closeErr) { /* ignore */ }
                        fos = null;
                    }
                }

                remaining -= bytesRead;
            }

            if (writeOk) {
                System.out.printf("  Saved '%s' to %s%n", fileName, SAVE_DIRECTORY);
                return true;
            }
            System.out.printf("  Finished receiving '%s' but did not save locally.%n", fileName);
            return false;

        } catch (IOException e) {
            System.out.println("  Error receiving '" + fileName + "': " + e.getMessage());
            return false;
        } finally {
            if (fos != null) {
                try { fos.close(); } catch (IOException e) { /* ignore */ }
            }
        }
    }

    /**
     * Prints RTT statistics: min, mean, max, and population standard deviation.
     * Called automatically after every MEASUREMENTS_PER_RUN attempts.
     *
     * @param count    number of successful measurements
     * @param batchSz  batch size used in this experiment
     * @param min      minimum RTT (ms)
     * @param max      maximum RTT (ms)
     * @param sum      sum of all RTTs (ms)
     * @param sumSq    sum of squares of all RTTs (ms²)
     */
    private void printStatistics(int count, int batchSz,
                                  double min, double max,
                                  double sum, double sumSq) {
        System.out.println("\n============================================");
        System.out.println(" RTT Statistics – Batch Size " + batchSz
                + "  (all " + TOTAL_FILES + " files per attempt)"
                + "  [" + count + " successful]");
        System.out.println("============================================");
        if (count == 0) {
            System.out.println(" No successful measurements to report.");
        } else {
            double mean   = sum / count;
            double stdDev = Math.sqrt(Math.max(0.0, (sumSq / count) - (mean * mean)));
            System.out.printf(" Min    : %.3f ms%n", min);
            System.out.printf(" Mean   : %.3f ms%n", mean);
            System.out.printf(" Max    : %.3f ms%n", max);
            System.out.printf(" StdDev : %.3f ms%n", stdDev);
        }
        System.out.println("============================================\n");
    }

    private void closeAll() {
        try { if (userInput != null) userInput.close(); } catch (IOException e) { /* ignore */ }
        try { if (dataIn    != null) dataIn.close();    } catch (IOException e) { /* ignore */ }
        try { if (dataOut   != null) dataOut.close();   } catch (IOException e) { /* ignore */ }
        try { if (socket    != null) socket.close();    } catch (IOException e) { /* ignore */ }
    }

    // -------------------------------------------------------------------------
    // Entry point
    // -------------------------------------------------------------------------
    public static void main(String[] args) {
        if (args.length != 2) {
            System.out.println("Usage: java client [serverURL] [port_number]");
            return;
        }

        String serverURL = args[0];
        int port;
        try {
            port = Integer.parseInt(args[1]);
        } catch (NumberFormatException e) {
            System.out.println("Invalid port number: " + args[1]);
            return;
        }

        new client(serverURL, port);
    }
}
