/**
 * CIS4930 Internet Storage Systems - Programming Assignment #3
 * Client: connects to the server, generates a random file ordering, then runs
 *         5 round-trip measurements for each batch size (1, 2, and 3).
 *         Statistics (min, mean, max, std-dev) are printed automatically
 *         after every 5 attempts. The user can also type "bye" to disconnect.
 *
 * to compile: javac server.java client.java
 * to run:     java client [serverURL] [port_number]
 */

import java.net.*;
import java.io.*;
import java.util.Arrays;
import java.util.Random;

public class client {

    // Local folder where received files are saved.
    private static final String SAVE_DIRECTORY       = "./received_files/";

    // Total number of BMP files available on the server (PA#2 5 + 5 new).
    private static final int    TOTAL_FILES           = 10;

    // Number of round-trip measurements per batch-size experiment.
    private static final int    MEASUREMENTS_PER_RUN  = 5;

    // Batch sizes to test.
    private static final int[]  BATCH_SIZES           = {1, 2, 3};

    // All file names available on the server.
    private static final String[] FILE_NAMES = {
        "sample01.bmp", "sample02.bmp", "sample03.bmp", "sample04.bmp", "sample05.bmp",
        "sample06.bmp", "sample07.bmp", "sample08.bmp", "sample09.bmp", "sample10.bmp"
    };

    // Network / IO handles.
    private Socket           socket;
    private DataInputStream  dataIn;
    private DataOutputStream dataOut;
    private BufferedReader   userInput;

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

            // Generate a random ordering of all 10 file names (Fisher-Yates).
            String[] randomOrder = generateRandomOrder();
            System.out.println("Random file order: " + Arrays.toString(randomOrder));
            System.out.println();

            // Interactive command loop.
            printHelp();
            while (true) {
                System.out.print("Enter command ('SEND <batch_size>', or 'bye'): ");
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

                } else if (line.toUpperCase().startsWith("SEND")) {
                    // Parse batch size from "SEND <n>".
                    int batchSize = parseBatchSize(line);
                    if (batchSize < 1) {
                        System.out.println("Invalid batch size. Please enter 1, 2, or 3.\n");
                        continue;
                    }
                    // Run MEASUREMENTS_PER_RUN timed round-trips for this batch size.
                    runExperiment(batchSize, randomOrder);

                } else {
                    System.out.println("Unknown command. " + line);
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
        System.out.println("  SEND 1   – run 5 RTT measurements with batch size 1");
        System.out.println("  SEND 2   – run 5 RTT measurements with batch size 2");
        System.out.println("  SEND 3   – run 5 RTT measurements with batch size 3");
        System.out.println("  bye      – disconnect from server\n");
    }

    /**
     * Parses the batch size integer from a command string like "SEND 2".
     * Returns -1 if the value is missing or invalid.
     */
    private int parseBatchSize(String command) {
        String[] parts = command.trim().split("\\s+");
        if (parts.length < 2) return -1;
        try {
            int n = Integer.parseInt(parts[1]);
            return (n >= 1) ? n : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Produces a random permutation of FILE_NAMES using the Fisher-Yates
     * shuffle with a seeded Random so each client gets its own unique order.
     */
    private String[] generateRandomOrder() {
        String[] order = Arrays.copyOf(FILE_NAMES, FILE_NAMES.length);
        Random rand = new Random(); // unseeded → different on each run
        for (int i = order.length - 1; i > 0; i--) {
            int j   = rand.nextInt(i + 1);
            String tmp = order[i];
            order[i]   = order[j];
            order[j]   = tmp;
        }
        return order;
    }

    /**
     * Runs MEASUREMENTS_PER_RUN timed round-trips for the given batchSize.
     * After all attempts the statistics are printed automatically.
     *
     * Each round-trip:
     *   1. Pick next batchSize files from the random order (wrapping).
     *   2. Send "SEND" command + batch size + file names.
     *   3. Receive all files in the batch.
     *   4. Record RTT.
     *
     * @param batchSize   number of files per single "SEND" round-trip
     * @param randomOrder shuffled array of file names
     */
    private void runExperiment(int batchSize, String[] randomOrder) throws IOException {
        System.out.println("\n========================================");
        System.out.println(" Experiment: batch size = " + batchSize);
        System.out.println(" " + MEASUREMENTS_PER_RUN + " round-trips");
        System.out.println("========================================");

        double minRTT   = Double.MAX_VALUE;
        double maxRTT   = Double.NEGATIVE_INFINITY;
        double sumRTT   = 0.0;
        double sumSqRTT = 0.0;
        int    counted  = 0;   // successful measurements
        int    fileIdx  = 0;   // rolling index into randomOrder

        for (int attempt = 1; attempt <= MEASUREMENTS_PER_RUN; attempt++) {

            // Select batchSize files in random order (wrap around if needed).
            String[] batchFiles = new String[batchSize];
            for (int i = 0; i < batchSize; i++) {
                batchFiles[i] = randomOrder[fileIdx % TOTAL_FILES];
                fileIdx++;
            }

            System.out.printf("%nAttempt %d – requesting: %s%n",
                    attempt, Arrays.toString(batchFiles));

            // ---- start RTT timer ----
            long startNano = System.nanoTime();

            // Send "SEND" + batch size + file names.
            dataOut.writeUTF("SEND");
            dataOut.writeInt(batchSize);
            for (String fname : batchFiles) {
                dataOut.writeUTF(fname);
            }
            dataOut.flush();

            // Receive every file in this batch.
            boolean batchOk = true;
            for (int i = 0; i < batchSize; i++) {
                String status = dataIn.readUTF();

                if (status.equals("FILE_FOUND")) {
                    String receivedName = dataIn.readUTF();
                    if (!receiveFile(receivedName)) {
                        batchOk = false;
                    }
                } else if (status.equals("FILE_ERROR")) {
                    String errMsg = dataIn.readUTF();
                    System.out.println("  Error from server: " + errMsg);
                    batchOk = false;
                } else {
                    // Unexpected token (e.g., "Please type a different command")
                    System.out.println("  Unexpected server response: " + status);
                    batchOk = false;
                }
            }

            // ---- stop RTT timer ----
            long endNano = System.nanoTime();
            double rttMs = (endNano - startNano) / 1_000_000.0;

            System.out.printf("  RTT: %.3f ms%n", rttMs);

            if (batchOk) {
                counted++;
                sumRTT   += rttMs;
                sumSqRTT += rttMs * rttMs;
                if (rttMs < minRTT) minRTT = rttMs;
                if (rttMs > maxRTT) maxRTT = rttMs;
            }
        }

        // Statistics are printed automatically after all attempts.
        printStatistics(counted, batchSize, minRTT, maxRTT, sumRTT, sumSqRTT);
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
        try {
            long fileSize = dataIn.readLong();
            System.out.printf("  Receiving '%s' (%d bytes)...%n", fileName, fileSize);

            File outFile = new File(SAVE_DIRECTORY + fileName);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                byte[] buffer    = new byte[4096];
                long   remaining = fileSize;
                while (remaining > 0) {
                    int toRead    = (int) Math.min(buffer.length, remaining);
                    int bytesRead = dataIn.read(buffer, 0, toRead);
                    if (bytesRead == -1) {
                        throw new IOException("Stream ended before all bytes were received.");
                    }
                    fos.write(buffer, 0, bytesRead);
                    remaining -= bytesRead;
                }
            }
            System.out.printf("  Saved '%s' to %s%n", fileName, SAVE_DIRECTORY);
            return true;

        } catch (IOException e) {
            System.out.println("  Error receiving '" + fileName + "': " + e.getMessage());
            return false;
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
                + "  (" + count + " measurement(s))");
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
